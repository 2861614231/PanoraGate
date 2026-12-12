"""Explicit Linux host smoke test for the packaged key commands.

Run as root on an isolated Linux Docker host, with JDK 21 and the built JAR:
  python3 deploy/tests/docker_key_smoke.py
  python3 deploy/tests/docker_key_smoke.py --docker  # cached mysql:8.0 + redis:7.0, no pulls
No real deployment is read. The Docker mode uses a unique project and an ephemeral loopback port.
"""
from __future__ import annotations

import argparse
import base64
import fcntl
import os
import pathlib
import shutil
import stat
import subprocess
import tempfile
import uuid
import zipfile

REPO = pathlib.Path(__file__).resolve().parents[2]
MASTER = "PANORAGATE_CREDENTIAL_MASTER_KEY"
TOKEN = "PANORAGATE_TOKEN_SECRET"


def run(command, *, env=None, success=True, timeout=180):
    result = subprocess.run(command, cwd=REPO, env=env, text=True, capture_output=True, timeout=timeout)
    if (result.returncode == 0) != success:
        # Maintenance/database output may contain sensitive details. Only report the operation name/status.
        raise RuntimeError(f"Smoke operation failed: {pathlib.Path(command[0]).name} (status {result.returncode})")
    return result.stdout + result.stderr


def local_smoke(root, jar, env):
    command = ["java", "-jar", str(jar)]
    output = run(command + ["init-secrets"], env=env)
    secrets = root / "secrets"
    server = secrets / "server"
    values = {p.name: p.read_text() for p in server.iterdir()}
    assert all(value not in output for value in values.values())
    assert len(base64.b64decode(values[MASTER], validate=True)) == 16
    assert len(base64.b64decode(values[TOKEN], validate=True)) == 64
    assert (secrets / "instance-id").read_text() == (root / ".panoragate-instance-id").read_text()
    for path in (secrets, server, secrets / "redis", secrets / "mysql", secrets / "archive"):
        assert stat.S_IMODE(path.stat().st_mode) == 0o700
    for path in server.iterdir():
        attrs = path.stat()
        assert stat.S_IMODE(attrs.st_mode) == 0o600 and attrs.st_uid == 10001 and attrs.st_gid == 10001
    assert (secrets / "mysql" / "root-password").stat().st_uid == 0
    assert (root / "data" / "redis").stat().st_uid == 10001
    assert (root / "data" / "logs").stat().st_uid == 10001
    run(command + ["init-secrets"], env=env)
    assert values == {p.name: p.read_text() for p in server.iterdir()}
    master_path = server / MASTER
    os.chown(master_path, 0, 0)
    try:
        run(command + ["init-secrets"], env=env, success=False)
        assert master_path.read_text() == values[MASTER]
    finally:
        os.chown(master_path, 10001, 10001)
    os.chmod(master_path, 0o644)
    try:
        run(command + ["init-secrets"], env=env, success=False)
        assert master_path.read_text() == values[MASTER]
    finally:
        os.chmod(master_path, 0o600)
    with (secrets / "credential-key.lock").open("rb") as shared:
        fcntl.lockf(shared, fcntl.LOCK_SH | fcntl.LOCK_NB)
        run(command + ["rotate-token-secret"], env=env, success=False)
        assert (server / TOKEN).read_text() == values[TOKEN]
        fcntl.lockf(shared, fcntl.LOCK_UN)
    run(command + ["rotate-token-secret"], env=env)
    assert (server / TOKEN).read_text() != values[TOKEN]
    assert (server / MASTER).read_text() == values[MASTER]
    # Even before MySQL first boots, losing the entire secrets directory must not generate another key.
    saved = root / "test-saved-secrets"
    secrets.rename(saved)
    try:
        run(command + ["init-secrets"], env=env, success=False)
        assert not secrets.exists()
    finally:
        saved.rename(secrets)
    print("POSIX initialization, UID/mode, preserved keys, and cross-process exclusive-lock checks passed.")


def docker_smoke(root, jar, env, work):
    for image in ("mysql:8.0", "redis:7.0"):
        run(["docker", "image", "inspect", image])
    project = "pg-key-smoke-" + uuid.uuid4().hex[:16]
    override = work / "compose-test.yml"
    # Only this disposable fixture needs a host JDBC port. The production data bridge is internal.
    override.write_text("""services:
  mysql:
    image: mysql:8.0
    networks: [fixture]
    ports: ["127.0.0.1::3306"]
  redis:
    image: redis:7.0
networks:
  fixture: {}
""")
    empty_env = work / "compose-empty.env"
    empty_env.touch(mode=0o600)
    compose = ["docker", "compose", "--project-name", project, "--env-file", str(empty_env),
               "-f", str(REPO / "compose.yml"), "-f", str(override)]
    env = dict(env, PANORAGATE_DEPLOY_ROOT=str(root))
    try:
        run(compose + ["up", "-d", "--no-build", "--pull", "never", "--no-deps", "--wait", "--wait-timeout", "150", "mysql", "redis"], env=env, timeout=180)
        port = run(compose + ["port", "mysql", "3306"], env=env).strip().splitlines()[-1].rsplit(":", 1)[1]
        assert port.isdecimal() and 0 < int(port) < 65536
        # Extract only the test-relevant classes/dependencies from our own packaged application.
        extracted = work / "classpath"
        extracted.mkdir()
        allowed_jars = ("panoragate-core-", "bcprov-jdk18on-", "mysql-connector-j-", "spring-beans-", "spring-core-")
        with zipfile.ZipFile(jar) as archive:
            for entry in archive.infolist():
                name = entry.filename
                if (name.startswith("BOOT-INF/classes/com/panora/gate/bootstrap/keys/") and name.endswith(".class")) or (
                        name.startswith("BOOT-INF/lib/") and pathlib.PurePosixPath(name).name.startswith(allowed_jars) and name.endswith(".jar")):
                    archive.extract(entry, extracted)
        classes = work / "smoke-classes"
        classes.mkdir()
        cp = str(extracted / "BOOT-INF/classes") + ":" + str(extracted / "BOOT-INF/lib/*")
        run(["javac", "-cp", cp, "-d", str(classes), str(REPO / "deploy/tests/DockerKeySmoke.java")])
        db_url = f"jdbc:mysql://127.0.0.1:{port}/panoragate?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
        smoke_env = dict(env, PANORAGATE_DB_URL=db_url, PANORAGATE_DB_USER="panoragate", PANORAGATE_ROTATION_BACKUP_CONFIRMED="true")
        run(["java", "-cp", str(classes) + ":" + cp, "com.panora.gate.bootstrap.keys.DockerKeySmoke"], env=smoke_env)
        print("Disposable Compose MySQL/Redis healthchecks, mounted SQL scripts and real MySQL credential rewrap passed (cached 8.0/7.0).")
    finally:
        # The UUID-scoped project has only test containers and temporary bind mounts.
        run(compose + ["down", "--timeout", "10"], env=env, timeout=60)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--docker", action="store_true", help="also test an isolated Compose database and Redis with cached images")
    parser.add_argument("--jar", type=pathlib.Path, default=REPO / "panoragate-server/target/panoragate-server.jar")
    args = parser.parse_args()
    if os.name != "posix" or os.geteuid() != 0:
        raise SystemExit("Run this explicit test as root on Linux (all generated secrets and data are synthetic).")
    jar = args.jar.resolve(strict=True)
    work = pathlib.Path(tempfile.mkdtemp(prefix="panoragate-key-smoke-", dir="/tmp")).resolve()
    root = work / "deployment"
    root.mkdir(mode=0o700)
    env = dict(os.environ, PANORAGATE_DEPLOYMENT_PATH=str(root))
    try:
        local_smoke(root, jar, env)
        if args.docker:
            docker_smoke(root, jar, env, work)
    except BaseException:
        print(f"Smoke test did not complete. Protected test files retained at {work} for inspection.")
        raise
    else:
        if work.parent != pathlib.Path("/tmp").resolve() or not work.name.startswith("panoragate-key-smoke-"):
            raise RuntimeError("Refusing to remove an unexpected test directory")
        shutil.rmtree(work)


if __name__ == "__main__":
    main()
