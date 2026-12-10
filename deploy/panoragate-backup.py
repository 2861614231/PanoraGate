#!/usr/bin/env python3
"""Offline MySQL + local-file backup/restore. Python 3.11+, MySQL 8 client tools.

Stop PanoraGate and all other database writers before backup/restore. Credentials
are read by MySQL from an owner-protected defaults file; they are never copied.
No command uses a shell, archive extraction, existing-target overwrite, or rm -r.
"""
from __future__ import annotations

import argparse
import contextlib
import csv
import datetime as dt
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import subprocess
import sys


class BackupError(Exception):
    pass


def checked_path(value: str | Path) -> Path:
    raw = Path(value).expanduser().absolute()
    for part in (raw, *raw.parents):
        if part.exists() or part.is_symlink():
            attrs = part.lstat()
            if stat.S_ISLNK(attrs.st_mode) or getattr(attrs, "st_file_attributes", 0) & 0x400:
                raise BackupError("Symlinks and Windows junctions are not allowed")
    return raw


def digest(file: Path) -> tuple[str, int]:
    file = checked_path(file)
    if not file.is_file() or file.stat().st_nlink != 1:
        raise BackupError("Expected a regular file without hard links")
    value = hashlib.sha256()
    count = 0
    with file.open("rb") as stream:
        while chunk := stream.read(1024 * 1024):
            value.update(chunk)
            count += len(chunk)
    return value.hexdigest(), count


def files(directory: Path, ignore_recording_lock: bool = False):
    directory = checked_path(directory)
    if not directory.is_dir():
        raise BackupError("A source directory is missing")
    for entry in sorted(directory.iterdir()):
        entry = checked_path(entry)
        if ignore_recording_lock and entry.name == ".panoragate.lock":
            continue
        if entry.is_dir():
            yield from files(entry)
        elif entry.is_file():
            if entry.stat().st_nlink != 1:
                raise BackupError("Hard-linked files are not allowed")
            yield entry
        else:
            raise BackupError("Unexpected filesystem entry")


def create_directory(directory: Path):
    directory = checked_path(directory)
    if not directory.parent.is_dir():
        raise BackupError("The target parent directory must already exist")
    directory.mkdir(mode=0o700, exist_ok=False)
    if os.name == "nt":
        # chmod does not provide a private DACL on Windows. Use SID-based ACLs,
        # avoiding localized account names and shell command interpolation.
        result = subprocess.run(["whoami", "/user", "/fo", "csv", "/nh"], capture_output=True, check=True, text=True)
        sid = list(csv.reader(result.stdout.splitlines()))[0][1]
        if not re.fullmatch(r"S-1-[0-9-]+", sid):
            raise BackupError("Cannot resolve the current Windows security identifier")
        subprocess.run(["icacls", str(directory), "/inheritance:r", "/grant:r", "*" + sid + ":(OI)(CI)F",
                        "*S-1-5-18:(OI)(CI)F", "*S-1-5-32-544:(OI)(CI)F"],
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=True)


def copy_file(source: Path, target: Path):
    source = checked_path(source)
    target = checked_path(target)
    if source.stat().st_nlink != 1:
        raise BackupError("Hard-linked files are not allowed")
    target.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
    with source.open("rb") as incoming, target.open("xb") as outgoing:
        os.chmod(target, 0o600)
        while chunk := incoming.read(1024 * 1024):
            outgoing.write(chunk)
        outgoing.flush()
        os.fsync(outgoing.fileno())


def check_separate(paths: list[Path]):
    for index, first in enumerate(paths):
        for other in paths[index + 1:]:
            if first == other or first in other.parents or other in first.parents:
                raise BackupError("Source and destination paths must not overlap")


def database_name(value: str) -> str:
    if not re.fullmatch(r"[A-Za-z][A-Za-z0-9_]{0,63}", value) or value.lower() in {"mysql", "information_schema", "performance_schema", "sys"}:
        raise BackupError("Use a dedicated database name containing ASCII letters, numbers and underscores")
    return value


def client_file(value: str) -> Path:
    result = checked_path(value)
    if not result.is_file():
        raise BackupError("MySQL defaults file is missing")
    if os.name != "nt" and result.stat().st_mode & 0o077:
        raise BackupError("MySQL defaults file must be accessible only to its owner")
    return result


def mysql_command(executable: str, defaults: Path, database: str | None = None):
    result = [executable, "--defaults-file=" + str(defaults), "--protocol=TCP", "--default-character-set=utf8mb4"]
    if database:
        result.append("--database=" + database)
    return result


def run_client(command: list[str], *, query: str | None = None, source: Path | None = None, output=None) -> bytes:
    with contextlib.ExitStack() as stack:
        incoming = stack.enter_context(source.open("rb")) if source else None
        result = subprocess.run(command, stdin=incoming, input=None if incoming else (query or "").encode("utf8"),
                                stdout=output if output is not None else subprocess.PIPE,
                                stderr=subprocess.PIPE, check=False)
        if result.returncode:
            # MySQL errors can quote SQL values. Keep them out of the terminal and backup.
            raise BackupError("MySQL client failed; review credentials, permissions and connectivity")
        return result.stdout or b""


def require_schema(mysql: str, defaults: Path, database: str, desktop: bool = True):
    tables = ("'sys_user','bus_fortress_asset','pg_ssh_session','pg_database_session',"
              "'pg_desktop_session','pg_desktop_approval','pg_fortress_audit_event'") if desktop else (
              "'sys_user','bus_fortress_asset','pg_ssh_session','pg_ssh_event','pg_database_session','pg_database_event'")
    query = ("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='" + database +
             "' AND table_name IN (" + tables + ");")
    count = run_client(mysql_command(mysql, defaults) + ["--batch", "--skip-column-names"], query=query).strip()
    if count != (b"7" if desktop else b"6"):
        raise BackupError("Expected PanoraGate tables for this backup format; current databases require V023")


@contextlib.contextmanager
def offline_lock(directory: Path):
    """Coordinate with LocalSessionRecorder's byte-range lock on Windows and POSIX."""
    directory = checked_path(directory)
    if not directory.is_dir():
        raise BackupError("Recording directory is missing")
    lock_file = checked_path(directory / ".panoragate.lock")
    with lock_file.open("a+b") as stream:
        acquired = False
        try:
            if os.name == "nt":
                import msvcrt
                stream.seek(0)
                msvcrt.locking(stream.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                import fcntl
                fcntl.lockf(stream, fcntl.LOCK_EX | fcntl.LOCK_NB, 1, 0)
            acquired = True
            yield
        except OSError as error:
            if not acquired:
                raise BackupError("Recording directory is in use; stop PanoraGate first") from error
            raise
        finally:
            if acquired:
                if os.name == "nt":
                    stream.seek(0)
                    msvcrt.locking(stream.fileno(), msvcrt.LK_UNLCK, 1)
                else:
                    fcntl.lockf(stream, fcntl.LOCK_UN, 1, 0)


def backup(args):
    if not args.offline:
        raise BackupError("Stop all writers, then pass --offline")
    database = database_name(args.database)
    defaults = client_file(args.defaults_file)
    target = checked_path(args.output)
    recordings, data = checked_path(args.recordings), checked_path(args.data)
    desktop = checked_path(args.desktop_recordings)
    check_separate([target, recordings, desktop, data, defaults])
    require_schema(args.mysql, defaults, database)
    unsupported = run_client(mysql_command(args.mysql, defaults) + ["--batch", "--skip-column-names"], query=(
        "SELECT (SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='" + database + "' AND (table_type <> 'BASE TABLE' OR engine <> 'InnoDB'))"
        "+(SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema='" + database + "')"
        "+(SELECT COUNT(*) FROM information_schema.routines WHERE routine_schema='" + database + "')"
        "+(SELECT COUNT(*) FROM information_schema.events WHERE event_schema='" + database + "');")).strip()
    if unsupported != b"0":
        raise BackupError("Only the application InnoDB tables are supported; custom views, triggers, routines and events require a separate backup plan")
    with offline_lock(recordings), offline_lock(desktop):
        active = run_client(mysql_command(args.mysql, defaults, database) + ["--batch", "--skip-column-names"],
                            query="SELECT (SELECT COUNT(*) FROM pg_ssh_session WHERE state IN ('CONNECTING','ACTIVE')) + (SELECT COUNT(*) FROM pg_database_session WHERE state IN ('CONNECTING','ACTIVE')) + (SELECT COUNT(*) FROM pg_desktop_session WHERE state IN ('CONNECTING','ACTIVE'));").strip()
        if active != b"0":
            raise BackupError("Active sessions exist; cleanly stop PanoraGate first")
        source_files = [(group, root, file) for group, root in (("recordings", recordings), ("desktop-recordings", desktop), ("data", data)) for file in files(root, group != "data")]
        before = {(group, file.relative_to(root).as_posix()): digest(file) for group, root, file in source_files}
        create_directory(target)
        dump = target / "database.sql"
        with dump.open("xb") as output:
            os.chmod(dump, 0o600)
            run_client([args.mysqldump, "--defaults-file=" + str(defaults), "--protocol=TCP", "--default-character-set=utf8mb4",
                        "--single-transaction", "--quick", "--hex-blob", "--no-tablespaces", "--set-gtid-purged=OFF",
                        "--skip-add-locks", "--skip-add-drop-table", "--skip-triggers", database], output=output)
            output.flush()
            os.fsync(output.fileno())
        if dump.stat().st_size == 0:
            raise BackupError("MySQL dump is empty")
        for group, root, source in source_files:
            copy_file(source, target / group / source.relative_to(root))
        after_files = [(group, root, file) for group, root in (("recordings", recordings), ("desktop-recordings", desktop), ("data", data)) for file in files(root, group != "data")]
        after = {(group, file.relative_to(root).as_posix()): digest(file) for group, root, file in after_files}
        if before != after:
            raise BackupError("Sources changed during backup; incomplete backup has no manifest")
        (target / "desktop-recordings").mkdir(mode=0o700, exist_ok=True)
        (target / "recordings").mkdir(mode=0o700, exist_ok=True)
        (target / "data").mkdir(mode=0o700, exist_ok=True)
        inventory = []
        for source in files(target):
            sha256, size = digest(source)
            inventory.append({"path": source.relative_to(target).as_posix(), "sha256": sha256, "size": size})
        manifest = {"format": "panoragate-offline-v2", "createdAt": dt.datetime.now(dt.timezone.utc).isoformat(),
                    "sourceDatabase": database, "files": inventory,
                    "separatelyRequired": ["credential-master-key", "deployment-configuration", "native-ssh-host-key"]}
        with (target / "manifest.json").open("x", encoding="utf8", newline="\n") as output:
            os.chmod(target / "manifest.json", 0o600)
            json.dump(manifest, output, ensure_ascii=False, indent=2)
            output.write("\n")
            output.flush()
            os.fsync(output.fileno())
    verify(target)
    print("Backup complete and SHA-256 verified; keys and configuration require separate protected backup.")


def safe_relative(value: str) -> Path:
    if not isinstance(value, str) or "\\" in value or ":" in value or "\x00" in value:
        raise BackupError("Invalid manifest path")
    parts = value.split("/")
    if any(part in {"", ".", ".."} for part in parts) or parts[0] not in {"database.sql", "recordings", "desktop-recordings", "data"}:
        raise BackupError("Invalid manifest path")
    if parts[0] == "database.sql" and len(parts) != 1 or parts[0] != "database.sql" and len(parts) < 2:
        raise BackupError("Invalid manifest entry")
    if any(part.endswith((" ", ".")) or any(ord(char) < 32 for char in part) for part in parts):
        raise BackupError("Invalid manifest path component")
    for part in parts:
        if any(char in part for char in '<>"|?*') or re.fullmatch(r"(?i:CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\..*)?", part):
            raise BackupError("Reserved manifest path component")
    return Path(*parts)


def verify(directory: str | Path):
    root = checked_path(directory)
    manifest_file = checked_path(root / "manifest.json")
    if not manifest_file.is_file() or manifest_file.stat().st_size > 32 * 1024 * 1024:
        raise BackupError("Backup manifest is missing or too large")
    manifest = json.loads(manifest_file.read_text(encoding="utf8"))
    if manifest.get("format") not in {"panoragate-offline-v1", "panoragate-offline-v2"} or not isinstance(manifest.get("files"), list):
        raise BackupError("Unknown backup format")
    database_name(manifest["sourceDatabase"])
    entries = manifest["files"]
    seen = set()
    for entry in entries:
        relative = safe_relative(entry["path"])
        key = relative.as_posix().casefold()
        if key in seen:
            raise BackupError("Duplicate manifest path")
        seen.add(key)
        if not re.fullmatch(r"[a-f0-9]{64}", entry["sha256"]) or type(entry["size"]) is not int or entry["size"] < 0:
            raise BackupError("Invalid manifest checksum")
        sha256, size = digest(root / relative)
        if sha256 != entry["sha256"] or size != entry["size"]:
            raise BackupError("Backup checksum mismatch")
    actual = {file.relative_to(root).as_posix().casefold() for file in files(root) if file != manifest_file}
    if seen != actual or "database.sql" not in seen or (root / "database.sql").stat().st_size == 0:
        raise BackupError("Backup file set does not match its manifest")
    return manifest


def restore(args):
    if not args.offline:
        raise BackupError("Stop all writers, then pass --offline")
    root = checked_path(args.backup)
    manifest = verify(root)
    database = database_name(args.database)
    if database.lower() == manifest["sourceDatabase"].lower():
        raise BackupError("Restore requires a distinct database name")
    defaults = client_file(args.defaults_file)
    recordings, data = checked_path(args.recordings), checked_path(args.data)
    desktop = checked_path(args.desktop_recordings)
    check_separate([root, recordings, desktop, data, defaults])
    for target in (recordings, desktop, data):
        if target.exists() or not target.parent.is_dir():
            raise BackupError("Restore file targets must be new directories with existing parents")
    count = run_client(mysql_command(args.mysql, defaults) + ["--batch", "--skip-column-names"],
                       query="SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name='" + database + "';").strip()
    if count != b"0":
        raise BackupError("Restore requires a new database that does not exist")
    # Preserve the original backup and any partial restore for inspection on error.
    create_directory(recordings)
    create_directory(desktop)
    create_directory(data)
    run_client(mysql_command(args.mysql, defaults), query="CREATE DATABASE `" + database + "` CHARACTER SET utf8mb4;")
    run_client(mysql_command(args.mysql, defaults, database) + ["--binary-mode=1", "--local-infile=0"], source=root / "database.sql")
    for entry in manifest["files"]:
        relative = safe_relative(entry["path"])
        if relative.parts[0] == "database.sql":
            continue
        target_root = {"recordings": recordings, "desktop-recordings": desktop, "data": data}[relative.parts[0]]
        destination = target_root.joinpath(*relative.parts[1:])
        copy_file(root / relative, destination)
        if digest(destination) != (entry["sha256"], entry["size"]):
            raise BackupError("Restored file checksum mismatch")
    require_schema(args.mysql, defaults, database, manifest["format"] == "panoragate-offline-v2")
    print("Restore complete in a NEW database and NEW directories. Restore matching keys/configuration separately before isolated validation.")


def parser():
    result = argparse.ArgumentParser(description=__doc__)
    commands = result.add_subparsers(dest="command", required=True)
    check = commands.add_parser("verify", help="Verify a backup without contacting any database")
    check.add_argument("--backup", required=True)
    for name in ("backup", "restore"):
        command = commands.add_parser(name)
        command.add_argument("--defaults-file", required=True, help="Protected MySQL [client] defaults file; never command-line passwords")
        command.add_argument("--database", required=True)
        command.add_argument("--mysql", default="mysql")
        command.add_argument("--recordings", required=True, help="SSH recording directory")
        command.add_argument("--desktop-recordings", required=True, help="RDP/VNC private recording directory")
        command.add_argument("--data", required=True)
        command.add_argument("--offline", action="store_true", help="Confirm PanoraGate and all other writers are stopped")
        if name == "backup":
            command.add_argument("--output", required=True)
            command.add_argument("--mysqldump", default="mysqldump")
        else:
            command.add_argument("--backup", required=True)
    return result


def main():
    args = parser().parse_args()
    try:
        if args.command == "backup":
            backup(args)
        elif args.command == "restore":
            restore(args)
        else:
            verify(args.backup)
            print("Backup file inventory and SHA-256 checksums verified.")
        return 0
    except BackupError as error:
        print("Operation failed: " + str(error) + ". Partial output is preserved; choose a new target for retry.", file=sys.stderr)
        return 1
    except (OSError, ValueError, KeyError, TypeError, subprocess.SubprocessError):
        # Do not echo exceptions: paths, credentials, SQL data may be embedded in them.
        print("Operation failed. Check offline state, protected paths, MySQL client setup and backup integrity. Partial output is preserved; choose a new target for retry.", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
