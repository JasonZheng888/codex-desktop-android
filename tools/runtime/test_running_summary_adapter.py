"""Summary compatibility updates preserve authenticated archive upgrade receipts."""
import copy
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import struct
import tempfile
import unittest
from unittest.mock import patch

if os.name == 'posix':
    spec = importlib.util.spec_from_file_location('adapter_summary', Path(__file__).with_name('install-workspace-provider.py'))
    adapter = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(adapter)


def fixture():
    data = [b'let x,y,z,a,b;', b'const labels=2;', b'unchanged']
    names = ['provider.js', 'summary.js', 'other.txt']
    header = {'files': {}}
    offset = 0
    for name, content in zip(names, data):
        header['files'][name] = dict(size=len(content), offset=str(offset), integrity=dict(
            algorithm='SHA256', hash=hashlib.sha256(content).hexdigest(), blockSize=8,
            blocks=[hashlib.sha256(content[i:i+8]).hexdigest() for i in range(0, len(content), 8)]))
        offset += len(content)
    raw = json.dumps(header, separators=(',', ':')).encode()
    padded = raw + b'\0' * (-len(raw) % 4)
    pickle = struct.pack('<II', len(padded)+4, len(raw)) + padded
    source = struct.pack('<II', 4, len(pickle)) + pickle + b''.join(data)
    descriptor = dict(module=names[0], sha256=hashlib.sha256(data[0]).hexdigest(),
        names=['x', 'y', 'z', 'a', 'b'], runningSummary=[dict(module=names[1],
        sha256=hashlib.sha256(data[1]).hexdigest(), replacements=[dict(before='labels=2', after='labels=1')])])
    return source, hashlib.sha256(source).hexdigest(), descriptor


@unittest.skipUnless(os.name == 'posix', 'Actual POSIX archive publication required')
class SummaryAdapterTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix='summary-adapter-')
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.asar, self.state = self.root/'app.asar', self.root/'state'
        self.source, self.sha, self.descriptor = fixture()
        self.asar.write_bytes(self.source)
        self.known = patch.dict(adapter.KNOWN, {self.sha: self.descriptor}, clear=True)
        self.known.start()
        self.addCleanup(self.known.stop)

    def test_original_install_changes_only_reviewed_members_and_integrity(self):
        result = adapter.install(self.asar, self.state)
        self.assertEqual(result['modifiedModules'], ['provider.js', 'summary.js'])
        adapted = self.asar.read_bytes()
        self.assertIn(b'const labels=1;', adapted)
        self.assertTrue(adapted.endswith(b'unchanged'))
        self.assertEqual('current', adapter.install(self.asar, self.state)['status'])
        self.assertEqual(self.source, (self.state/(self.sha+'.official.asar')).read_bytes())

    def test_previous_archive_and_receipt_upgrade_without_replacing_backup(self):
        old = copy.deepcopy(self.descriptor)
        old.pop('runningSummary')
        adapter.KNOWN[self.sha] = old
        adapter.install(self.asar, self.state)
        before = self.asar.read_bytes()
        adapter.KNOWN[self.sha] = self.descriptor
        self.assertEqual('upgrade-required', adapter.install(self.asar, self.state, True)['clientState'])
        self.assertEqual(before, self.asar.read_bytes())
        adapter.install(self.asar, self.state)
        self.assertIn(b'const labels=1;', self.asar.read_bytes())
        self.assertEqual('current', adapter.install(self.asar, self.state)['status'])

    def test_interrupted_publication_recovers_using_previous_receipt(self):
        old = copy.deepcopy(self.descriptor)
        old.pop('runningSummary')
        adapter.KNOWN[self.sha] = old
        adapter.install(self.asar, self.state)
        adapter.KNOWN[self.sha] = self.descriptor
        def fail(name):
            if name == 'after-rename:app.asar':
                raise RuntimeError('interrupted')
        with patch.object(adapter, 'checkpoint', fail), self.assertRaises(RuntimeError):
            adapter.install(self.asar, self.state)
        adapter.install(self.asar, self.state)
        self.assertEqual('current', adapter.install(self.asar, self.state)['status'])

    def test_unknown_bytes_or_anchor_are_refused_before_mutation(self):
        for key, value in [('sha256', '0'*64), ('replacements', [dict(before='missing', after='anything')])]:
            with self.subTest(field=key):
                original = self.descriptor['runningSummary'][0][key]
                self.descriptor['runningSummary'][0][key] = value
                with self.assertRaises(ValueError):
                    adapter.install(self.asar, self.state)
                self.assertEqual(self.source, self.asar.read_bytes())
                self.assertFalse(self.state.exists())
                self.descriptor['runningSummary'][0][key] = original


if __name__ == '__main__':
    unittest.main()
