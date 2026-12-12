#!/usr/bin/env python3
"""Verify Compose boundaries without starting the application. --docker adds isolated gateway checks."""
import argparse
import http.client
import json
import os
from pathlib import Path
import ssl
import subprocess
import tempfile
import uuid

ROOT = Path(__file__).resolve().parents[2]
IMAGE = "nginx:stable-alpine"
EXTENSION = "deploy/docker/extensions/compose.proxy.example.yml"


def run(*args, env=None, timeout=90):
    if env is None:
        env = {k: v for k, v in os.environ.items() if not k.startswith("COMPOSE_")}
    return subprocess.run(args, cwd=ROOT, env=env, text=True, stdout=subprocess.PIPE,
                          check=True, timeout=timeout).stdout


def model(*overlays, profiles=False, **settings):
    # Do not load an operator's deployment configuration, secrets or project overrides.
    env = {k: v for k, v in os.environ.items() if not k.startswith(("COMPOSE_", "PANORAGATE_"))}
    args = ["docker", "compose", "--env-file", os.devnull, "-f", "compose.yml"]
    for file in overlays:
        args += ["-f", file]
    if profiles:
        args += ["--profile", "*"]
    return json.loads(run(*args, "config", "--format", "json", env={**env, **settings}))


def verify_layout():
    base = model()
    services = base["services"]
    expected = {"web": {"edge", "service"}, "server": {"service", "data", "assets"},
                "mysql": {"data"}, "redis": {"data"}}
    assert {name: set(s["networks"]) for name, s in services.items()} == expected
    assert {k for k, n in base["networks"].items() if n.get("internal")} == {"data", "service"}
    assert all(s.get("healthcheck") for s in services.values())
    for name, dependencies in (("web", {"server"}), ("server", {"mysql", "redis"})):
        assert set(services[name]["depends_on"]) == dependencies
        assert all(dep["condition"] == "service_healthy" for dep in services[name]["depends_on"].values())
    assert {k for k, s in services.items() if s.get("ports")} == {"web"}
    port, = services["web"]["ports"]
    assert (port["host_ip"], port["published"], port["target"]) == ("127.0.0.1", "8088", 80)
    assert services["web"]["read_only"] and not services["web"].get("volumes")
    maintenance = model(profiles=True)["services"]
    assert set(maintenance) == set(services) | {"init-secrets", "rotate-token-secret", "rotate-credential-key"}
    assert set(maintenance["rotate-credential-key"]["networks"]) == {"data"}
    for name in ("init-secrets", "rotate-token-secret"):
        assert maintenance[name]["network_mode"] == "none"
    tls = model("compose.https.yml", PANORAGATE_TLS_DIR="/tmp/pg-demo-tls", PANORAGATE_HTTPS_PORT="8443",
                PANORAGATE_WEB_ORIGINS="https://localhost:8443")["services"]
    port, = tls["web"]["ports"]
    assert (port["host_ip"], port["published"], port["target"]) == ("127.0.0.1", "8443", 443)
    assert {v["target"] for v in tls["web"]["volumes"]} == {"/run/panoragate-tls", "/etc/nginx/panoragate/listener.inc"}
    assert all(v["read_only"] and not v["bind"].get("create_host_path") for v in tls["web"]["volumes"])
    assert tls["server"]["environment"]["PANORAGATE_WEB_ORIGINS"] == "https://localhost:8443"
    # Render only. No extension images or external services are contacted.
    extension = model(EXTENSION, PANORAGATE_PROXY_IMAGE="example.invalid/placeholder:test")
    proxy = extension["services"]["app-proxy"]
    assert not any(proxy.get(k) for k in ("ports", "volumes", "secrets"))
    assert set(proxy["networks"]) == {"app-inlet", "app-control", "app-egress"}
    for name, link in (("web", "app-inlet"), ("server", "app-control")):
        assert set(extension["services"][name]["networks"]) == expected[name] | {link}
        assert extension["networks"][link]["internal"]
    print("Community, TLS, maintenance and extension network contracts passed.", flush=True)


def mount_gateway(web, tls):
    mounts = web.setdefault("volumes", [])
    nginx = ROOT / "deploy/docker"
    mounts.append(f"{nginx}/nginx.conf:/etc/nginx/conf.d/default.conf:ro")
    for path in (nginx / "nginx").glob("*.inc"):
        if not (tls and path.name == "listener.inc"):
            mounts.append(f"{path}:/etc/nginx/panoragate/{path.name}:ro")


def gateway(work, tls):
    # Use the production web configuration and a disposable nginx echo upstream, not a live backend.
    settings = model("compose.https.yml", PANORAGATE_TLS_DIR=str(work / "cert"),
                     PANORAGATE_WEB_ORIGINS="https://127.0.0.1") if tls else model()
    web = settings["services"]["web"]
    web.pop("build")
    target = 443 if tls else 80
    web.update(image=IMAGE, restart="no", ports=[f"127.0.0.1::{target}"])
    mount_gateway(web, tls)
    upstream = work / "upstream.conf"
    upstream.write_text('server { listen 8080; location / { return 200 "$uri|$args|$http_upgrade|$http_connection|$http_x_forwarded_proto|$http_sec_websocket_protocol"; } }')
    server = {"image": IMAGE, "networks": ["service", "data", "assets"],
              "volumes": [f"{upstream}:/etc/nginx/conf.d/default.conf:ro"],
              "healthcheck": {"test": ["CMD", "wget", "-qO-", "http://127.0.0.1:8080/"], "interval": "1s"}}
    fixture = work / "fixture.json"
    fixture.write_text(json.dumps({"services": {"web": web, "server": server}, "networks": {
        name: {"internal": net.get("internal", False)} for name, net in settings["networks"].items()}}))
    cli = ["docker", "compose", "--env-file", os.devnull, "-p", "pg-gateway-" + uuid.uuid4().hex[:12], "-f", str(fixture)]
    try:
        run(*cli, "up", "--no-build", "--pull", "never", "-d", "--wait", "--wait-timeout", "40")
        run(*cli, "exec", "-T", "web", "nginx", "-t")
        port = int(run(*cli, "port", "web", str(target)).strip().rsplit(":", 1)[1])
        def request(path, headers=None):
            if tls:
                context = ssl.create_default_context(cafile=str(work / "cert/fullchain.pem"))
                conn = http.client.HTTPSConnection("127.0.0.1", port, context=context, timeout=6)
            else:
                conn = http.client.HTTPConnection("127.0.0.1", port, timeout=6)
            try:
                conn.request("GET", path, headers=headers or {})
                response = conn.getresponse()
                assert response.status == 200, (path, response.status)
                return response.read().decode()
            finally:
                conn.close()
        assert request("/fortress/workbench/targets") == request("/")
        scheme = "https" if tls else "http"
        assert request("/prod-api/getInfo?a=1") == f"/getInfo|a=1||close|{scheme}|"
        for ws in ("ssh", "desktop"):
            path = f"/fortress/{ws}/ws"
            assert request("/prod-api" + path, {"Upgrade": "websocket", "Connection": "Upgrade",
                    "Sec-WebSocket-Protocol": "panoragate"}) == f"{path}||websocket|upgrade|{scheme}|panoragate"
        for path in ("/fortress/desktop/sessions/a/files/download", "/fortress/ssh/sessions/a/sftp/transfers/b/upload"):
            assert request("/prod-api" + path).startswith(path + "|")
        print(f"{scheme}: gateway health, SPA fallback, API, upgrade headers and file routes passed.", flush=True)
    finally:
        run(*cli, "down", "--timeout", "5")


def stack(work):
    # Exercise the real compiled applications without rebuilding/publishing release images.
    # Do not mount an operator's directories or bind any fixed port, even when .env exists.
    if os.geteuid() != 0:
        raise SystemExit("The disposable stack uses rootful Linux Docker; run --stack as root.")
    jar = (ROOT / "panoragate-server/target/panoragate-server.jar").resolve(strict=True)
    dist = (ROOT / "panoragate-ui/dist").resolve(strict=True)
    assert (dist / "index.html").is_file()
    root = work / "deployment"
    root.mkdir(mode=0o700)
    settings = model(PANORAGATE_DEPLOY_ROOT=str(root), PANORAGATE_VNC_ENABLED="false", PANORAGATE_RDP_ENABLED="false")
    services = settings["services"]
    web, server = services["web"], services["server"]
    java = "eclipse-temurin:21-jre-jammy"
    for service in services.values():
        service.pop("build", None)
        service["restart"] = "no"
    server.update(image=java, working_dir="/opt/panoragate-app", entrypoint=["java", "-jar", "/app.jar"])
    server["volumes"].append(f"{jar}:/app.jar:ro")
    web.update(image=IMAGE, ports=["127.0.0.1::80"])
    mount_gateway(web, False)
    web["volumes"].append(f"{dist}:/usr/share/nginx/html:ro")
    for service in services.values():
        service["healthcheck"]["interval"] = "3s"
        run("docker", "image", "inspect", "--format", "{{.Id}}", service["image"])
    fixture = work / "community.json"
    fixture.write_text(json.dumps({"services": services, "networks": {
        k: {"internal": n.get("internal", False)} for k, n in settings["networks"].items()}}))
    cli = ["docker", "compose", "--env-file", os.devnull, "-p", "pg-community-" + uuid.uuid4().hex[:12], "-f", str(fixture)]
    run("docker", "run", "--rm", "--pull", "never", "--network", "none", "-v", f"{root}:/deployment",
        "-v", f"{jar}:/app.jar:ro", "--entrypoint", "java", java, "-jar", "/app.jar", "init-secrets")
    try:
        run(*cli, "up", "--pull", "never", "--no-build", "-d", "--wait", "--wait-timeout", "180", timeout=210)
        port = int(run(*cli, "port", "web", "80").strip().rsplit(":", 1)[1])
        for path, code in [("/", 200), ("/prod-api/", 200), ("/prod-api/getInfo", 401)]:
            conn = http.client.HTTPConnection("127.0.0.1", port, timeout=8)
            try:
                conn.request("GET", path)
                response = conn.getresponse()
                assert response.status == code, (path, response.status)
                if path == "/":
                    assert response.read() == (dist / "index.html").read_bytes()
            finally:
                conn.close()
        print("Four services healthy. Built SPA, Spring API, authentication boundary and data connections passed.")
    finally:
        run(*cli, "down", "--timeout", "15")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--docker", action="store_true", help="Run local gateway containers with a cached nginx image")
    parser.add_argument("--stack", action="store_true", help="Test compiled JAR + dist with temporary credentials and databases")
    args = parser.parse_args()
    verify_layout()
    if args.docker:
        with tempfile.TemporaryDirectory(prefix="pg-gateway-") as directory:
            work = Path(directory)
            cert = work / "cert"
            cert.mkdir(mode=0o700)
            run("openssl", "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1",
                "-nodes", "-days", "1", "-subj", "/CN=localhost", "-addext", "subjectAltName=IP:127.0.0.1",
                "-keyout", str(cert / "privkey.pem"), "-out", str(cert / "fullchain.pem"))
            gateway(work, False)
            gateway(work, True)
    if args.stack:
        with tempfile.TemporaryDirectory(prefix="pg-community-", dir="/tmp") as directory:
            stack(Path(directory))
