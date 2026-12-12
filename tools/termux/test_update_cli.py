"""Exercise the ADB updater with synthetic packages; no device or downloads."""
import hashlib
import io
import os
from pathlib import Path
import sys
import tarfile
import tempfile
import unittest
from contextlib import redirect_stdout
from unittest.mock import patch

import cli_transaction as tx
import update_cli as host


class CliUpdateTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.paths = [self.root / name for name in (*tx.PROGRAMS, tx.STATUS)]
        for path in self.paths:
            path.parent.mkdir(parents=True, exist_ok=True)
        self.pair = {}
        self.row = {}
        hashes = {}
        for v in (tx.STOCK, tx.UPDATE):
            self.pair[v] = [v.encode() + b'\0' + tx.ROOT.encode() + name.encode() for name in tx.PROGRAMS]
            self.row[v] = b'Package: codex\nInstalled-Size: ' + tx.SIZES[v] + b'\nVersion: ' + v.encode()
            hashes[v] = [hashlib.sha256(b).hexdigest() for b in [*self.pair[v], self.row[v]]]
        for path, data in zip(self.paths, self.pair[tx.STOCK]):
            path.write_bytes(data)
        self.status = self.paths[-1]
        self.original = (b'Package: local\nVersion: 0.175.0\n\n' + self.row[tx.STOCK] +
                         b'\n\nPackage: codex-extra\nInstalled-Size: 336460\n')
        self.status.write_bytes(self.original)
        for name, value in [('DIGESTS', hashes), ('prepare', self.prepare), ('require_idle', lambda: None)]:
            mock = patch.object(tx, name, value)
            mock.start()
            self.addCleanup(mock.stop)

    def prepare(self, stage, target):
        buf = io.BytesIO()
        prefix = './' + tx.ORIGINAL.decode().lstrip('/') + '/' if target == tx.UPDATE else ''
        with tarfile.open(mode='w:gz', fileobj=buf) as archive:
            for name, body in zip(tx.PROGRAMS, self.pair[target]):
                info = tarfile.TarInfo(prefix + name)
                info.size = len(body)
                archive.addfile(info, io.BytesIO(body.replace(tx.ROOT.encode(), tx.ORIGINAL)))
        buf.seek(0)
        with tarfile.open(mode='r|gz', fileobj=buf) as archive:
            tx.stage_programs(archive, stage, target)

    def test_roundtrip_preserves_other_records_and_is_idempotent(self):
        tx.switch(self.root, tx.UPDATE)
        self.assertEqual(tx.inspect(self.root)[0], [tx.UPDATE] * 3)
        self.assertEqual(self.status.read_bytes(), self.original.replace(self.row[tx.STOCK], self.row[tx.UPDATE]))
        with patch.object(tx, 'prepare', side_effect=AssertionError):
            tx.switch(self.root, tx.UPDATE)
        tx.switch(self.root, tx.STOCK)
        self.assertEqual(self.status.read_bytes(), self.original)
        self.assertEqual(tx.inspect(self.root)[0], [tx.STOCK] * 3)

    def test_missing_duplicate_or_modified_status_refused(self):
        for data in (b'', self.original + b'\n' + self.row[tx.STOCK], self.original.replace(b'336460', b'123')):
            self.status.write_bytes(data)
            with self.assertRaises(ValueError):
                tx.switch(self.root, tx.UPDATE)
            self.assertEqual(self.status.read_bytes(), data)
            self.assertEqual(self.paths[0].read_bytes(), self.pair[tx.STOCK][0])

    def test_unknown_binary_is_never_replaced(self):
        self.paths[1].write_bytes(b'custom')
        for target in (tx.STOCK, tx.UPDATE):
            with self.assertRaises(ValueError):
                tx.switch(self.root, target)
        self.assertEqual(self.paths[1].read_bytes(), b'custom')

    def test_staged_binary_must_have_pinned_digest(self):
        self.pair[tx.UPDATE][0] = b'unknown binary'
        with self.assertRaisesRegex(ValueError, 'checksum'):
            tx.switch(self.root, tx.UPDATE)
        self.assertEqual(tx.inspect(self.root)[0], [tx.STOCK] * 3)

    def test_interrupted_pair_allows_only_rollback(self):
        self.paths[0].write_bytes(self.pair[tx.UPDATE][0])
        with self.assertRaisesRegex(ValueError, 'rollback'):
            tx.switch(self.root, tx.UPDATE)
        tx.switch(self.root, tx.STOCK)
        self.assertEqual(tx.inspect(self.root)[0], [tx.STOCK] * 3)

    def test_replace_failure_restores_both_programs(self):
        replace = os.replace

        def fail_on_status(src, dst):
            if dst == self.status:
                raise OSError('injected failure')
            replace(src, dst)

        with patch.object(os, 'replace', fail_on_status), self.assertRaisesRegex(OSError, 'injected'):
            tx.switch(self.root, tx.UPDATE)
        self.assertEqual(tx.inspect(self.root)[0], [tx.STOCK] * 3)
        self.assertEqual(self.status.read_bytes(), self.original)
        self.assertFalse(list(self.root.glob('.cli-*')))

    def test_concurrent_package_changes_are_preserved(self):
        def change(stage, target):
            self.prepare(stage, target)
            self.status.write_bytes(self.original + b'\nPackage: added\n')

        with patch.object(tx, 'prepare', change), self.assertRaisesRegex(RuntimeError, 'changed'):
            tx.switch(self.root, tx.UPDATE)
        self.assertIn(b'Package: added', self.status.read_bytes())
        self.assertEqual(tx.inspect(self.root)[0], [tx.STOCK] * 3)

    def test_restart_during_staging_cancels_update(self):
        with patch.object(tx, 'require_idle', side_effect=[None, RuntimeError('busy')]), \
                self.assertRaisesRegex(RuntimeError, 'busy'):
            tx.switch(self.root, tx.UPDATE)
        self.assertEqual(tx.inspect(self.root)[0], [tx.STOCK] * 3)

    def test_rejects_corrupt_download_before_unpacking(self):
        with self.assertRaisesRegex(ValueError, 'SHA-256'):
            host.payload(self.status)

    def test_check_already_current_and_mixed_never_transfer(self):
        for args, state in [([], tx.STOCK), (['--apply'], tx.UPDATE), (['--apply'], 'mixed')]:
            with redirect_stdout(io.StringIO()), \
                    patch.object(sys, 'argv', ['update_cli.py', '-s', 'fixture', *args]), \
                    patch.object(host.subprocess, 'check_output', return_value=state.encode()) as adb, \
                    patch.object(host, 'payload', side_effect=AssertionError):
                if state == 'mixed':
                    with self.assertRaisesRegex(ValueError, 'rollback'):
                        host.main()
                else:
                    host.main()
                adb.assert_called_once()
                self.assertIn(' - check', adb.call_args.args[0][-1])


class IdleTests(unittest.TestCase):
    def test_only_worker_and_ps_may_share_uid(self):
        with patch.object(tx.os, 'getuid', return_value=10100, create=True), \
                patch.object(tx.os, 'getpid', return_value=20), \
                patch.object(tx.subprocess, 'Popen') as popen:
            ps = popen.return_value.__enter__.return_value
            ps.pid, ps.returncode = 21, 0
            idle = ' UID PID\n10100 20\n10100 21\n10001 22\n'
            ps.communicate.return_value = (idle, None)
            tx.require_idle()
            for listing in ('', 'UID PID\n10001 22\n', idle + '10100 23\n'):
                ps.communicate.return_value = (listing, None)
                with self.assertRaises(RuntimeError):
                    tx.require_idle()


if __name__ == '__main__':
    unittest.main()
