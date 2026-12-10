import contextlib
import importlib.util
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

SCRIPT = Path(__file__).resolve().parents[1] / "panoragate-backup.py"
SPEC = importlib.util.spec_from_file_location("panoragate_backup", SCRIPT)
backup = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(backup)


class BackupTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(prefix="panoragate-backup-test-")
        self.root = Path(self.tmp.name)
        self.recordings, self.data = self.root / "live-recordings", self.root / "live-data"
        self.recordings.mkdir()
        self.data.mkdir()
        self.desktop = self.root / "live-desktop"
        self.desktop.mkdir()
        (self.desktop / "synthetic.mp4").write_bytes(b"synthetic-desktop-video")
        (self.recordings / "synthetic.cast").write_bytes(b'{"version":2}\n[0,"o","synthetic"]\n')
        (self.data / "avatar").mkdir()
        (self.data / "avatar" / "manifest.json").write_bytes(b"synthetic-file-content")
        self.defaults = self.root / "mysql.cnf"
        self.defaults.write_text("[client]\nhost=127.0.0.1\nuser=synthetic\npassword=synthetic-not-for-output\n")
        self.defaults.chmod(0o600)
        self.output = self.root / "backup"
        self.commands = []

    def tearDown(self):
        self.tmp.cleanup()

    def args(self, **changes):
        values = dict(offline=True, database="panoragate", defaults_file=str(self.defaults),
                      recordings=str(self.recordings), desktop_recordings=str(self.desktop), data=str(self.data), output=str(self.output),
                      mysql="synthetic-mysql", mysqldump="synthetic-mysqldump", backup=str(self.output))
        values.update(changes)
        return SimpleNamespace(**values)

    def client(self, command, *, query=None, source=None, output=None):
        self.commands.append((command, query, source))
        if output is not None:
            output.write(b"-- Synthetic database export; no database was contacted.\nCREATE TABLE synthetic(id INT);\n")
            return b""
        if query and "table_name IN" in query:
            return b"7\n"
        if source:
            self.assertTrue(source.is_file())
        return b"0\n"

    def make_backup(self):
        with patch.object(backup, "run_client", side_effect=self.client), contextlib.redirect_stdout(io.StringIO()):
            backup.backup(self.args())
        return backup.verify(self.output)

    def test_backup_verify_and_restore_copy_data_to_distinct_targets(self):
        manifest = self.make_backup()
        self.assertEqual("panoragate-offline-v2", manifest["format"])
        self.assertEqual(4, len(manifest["files"]))
        self.assertNotIn("synthetic-not-for-output", (self.output / "manifest.json").read_text())
        self.assertFalse((self.output / "mysql.cnf").exists())
        restored_recordings, restored_data = self.root / "restored-recordings", self.root / "restored-data"
        with patch.object(backup, "run_client", side_effect=self.client), contextlib.redirect_stdout(io.StringIO()):
            backup.restore(self.args(database="panoragate_restore", recordings=str(restored_recordings), desktop_recordings=str(self.root / "restored-desktop"), data=str(restored_data)))
        self.assertEqual((self.recordings / "synthetic.cast").read_bytes(), (restored_recordings / "synthetic.cast").read_bytes())
        self.assertEqual(b"synthetic-desktop-video", (self.root / "restored-desktop" / "synthetic.mp4").read_bytes())
        self.assertEqual(b"synthetic-file-content", (restored_data / "avatar" / "manifest.json").read_bytes())
        dump_command = next(command for command, _, _ in self.commands if command[0] == "synthetic-mysqldump")
        self.assertEqual("--defaults-file=" + str(self.defaults), dump_command[1])
        self.assertNotIn("--databases", dump_command)
        self.assertTrue(all("synthetic-not-for-output" not in argument for command, _, _ in self.commands for argument in command))
        self.assertTrue(any(query and query.startswith("CREATE DATABASE `panoragate_restore`") for _, query, _ in self.commands))

    def test_tampered_backup_is_rejected_before_database_or_filesystem_mutation(self):
        self.make_backup()
        (self.output / "database.sql").write_bytes(b"tampered")
        with patch.object(backup, "run_client") as client:
            with self.assertRaises(backup.BackupError):
                backup.restore(self.args(database="restore", recordings=str(self.root / "new-recordings"), data=str(self.root / "new-data")))
            client.assert_not_called()
        self.assertFalse((self.root / "new-recordings").exists())

    def test_manifest_traversal_and_case_collisions_are_rejected(self):
        self.make_backup()
        file = self.output / "manifest.json"
        original = json.loads(file.read_text())
        for name in ("../outside", "recordings/../outside", "C:/outside", "recordings\\outside", "/absolute", "data/bad."):
            manifest = json.loads(json.dumps(original))
            manifest["files"][0]["path"] = name
            file.write_text(json.dumps(manifest))
            with self.assertRaises(backup.BackupError):
                backup.verify(self.output)
        manifest = json.loads(json.dumps(original))
        duplicate = dict(manifest["files"][0])
        duplicate["path"] = duplicate["path"].upper()
        manifest["files"].append(duplicate)
        file.write_text(json.dumps(manifest))
        with self.assertRaises(backup.BackupError):
            backup.verify(self.output)

    def test_extra_files_and_hard_links_are_rejected(self):
        self.make_backup()
        (self.output / "extra").write_text("unexpected")
        with self.assertRaises(backup.BackupError):
            backup.verify(self.output)
        linked = self.root / "hardlinked.cast"
        os.link(self.recordings / "synthetic.cast", linked)
        with self.assertRaises(backup.BackupError):
            backup.digest(linked)

    def test_restore_rejects_source_database_and_existing_destinations(self):
        self.make_backup()
        with patch.object(backup, "run_client") as client:
            with self.assertRaises(backup.BackupError):
                backup.restore(self.args())
            with self.assertRaises(backup.BackupError):
                backup.restore(self.args(database="new_database"))
            client.assert_not_called()

    def test_restore_rejects_any_existing_database_before_creating_directories(self):
        self.make_backup()
        with patch.object(backup, "run_client", return_value=b"1\n"):
            with self.assertRaises(backup.BackupError):
                backup.restore(self.args(database="new_database", recordings=str(self.root / "new-recordings"), data=str(self.root / "new-data")))
        self.assertFalse((self.root / "new-recordings").exists())

    def test_active_sessions_and_missing_offline_flag_prevent_backup(self):
        with patch.object(backup, "run_client") as client:
            with self.assertRaises(backup.BackupError):
                backup.backup(self.args(offline=False))
            client.assert_not_called()
        def active(command, **kwargs):
            query=kwargs.get("query", "")
            return b"7\n" if "table_name IN" in query else b"1\n" if "FROM pg_ssh_session" in query else b"0\n"
        with patch.object(backup, "run_client", side_effect=active):
            with self.assertRaises(backup.BackupError):
                backup.backup(self.args())
        self.assertFalse(self.output.exists())

    def test_database_sessions_are_included_in_offline_check(self):
        def database_active(command, **kwargs):
            query = kwargs.get("query", "")
            if "FROM pg_database_session" in query:
                self.assertIn("FROM pg_ssh_session", query)
                return b"1\n"
            return self.client(command, **kwargs)
        with patch.object(backup, "run_client", side_effect=database_active):
            with self.assertRaises(backup.BackupError):
                backup.backup(self.args())
        self.assertFalse(self.output.exists())

    def test_desktop_sessions_are_included_in_offline_check(self):
        def active(command, **kwargs):
            query = kwargs.get("query", "")
            if "FROM pg_desktop_session" in query:
                return b"1\n"
            return self.client(command, **kwargs)
        with patch.object(backup, "run_client", side_effect=active):
            with self.assertRaises(backup.BackupError):
                backup.backup(self.args())
        self.assertFalse(self.output.exists())

    def test_custom_database_objects_are_not_silently_omitted(self):
        def custom(command, **kwargs):
            query=kwargs.get("query", "")
            return b"1\n" if "information_schema.triggers" in query else self.client(command, **kwargs)
        with patch.object(backup, "run_client", side_effect=custom):
            with self.assertRaises(backup.BackupError):
                backup.backup(self.args())
        self.assertFalse(self.output.exists())

    def test_failed_dump_leaves_no_completed_manifest(self):
        def failed(command, **kwargs):
            if kwargs.get("output") is not None:
                kwargs["output"].write(b"partial")
                raise backup.BackupError("Synthetic dump failure")
            return self.client(command, **kwargs)
        with patch.object(backup, "run_client", side_effect=failed):
            with self.assertRaises(backup.BackupError):
                backup.backup(self.args())
        self.assertFalse((self.output / "manifest.json").exists())

    def test_changing_source_prevents_success_manifest(self):
        def changed(command, **kwargs):
            result = self.client(command, **kwargs)
            if kwargs.get("output") is not None:
                (self.recordings / "synthetic.cast").write_bytes(b"changed while copying")
            return result
        with patch.object(backup, "run_client", side_effect=changed):
            with self.assertRaises(backup.BackupError):
                backup.backup(self.args())
        self.assertFalse((self.output / "manifest.json").exists())

    def test_recording_lock_blocks_another_process(self):
        code = ("import runpy,sys; m=runpy.run_path(sys.argv[1]); "
                "ctx=m['offline_lock'](m['Path'](sys.argv[2])); ctx.__enter__(); ctx.__exit__(None,None,None)")
        with backup.offline_lock(self.recordings):
            result = subprocess.run([sys.executable, "-c", code, str(SCRIPT), str(self.recordings)], capture_output=True)
            self.assertNotEqual(0, result.returncode)
        result = subprocess.run([sys.executable, "-c", code, str(SCRIPT), str(self.recordings)], capture_output=True)
        self.assertEqual(0, result.returncode)


if __name__ == "__main__":
    unittest.main()
