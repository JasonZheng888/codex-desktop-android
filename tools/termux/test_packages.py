"""Exercise prefix relocation with real archive formats, including retries."""
import hashlib
import io
import tarfile
import unittest
import relocate_packages as packages


def tar(entries):
    output=io.BytesIO()
    with tarfile.open(fileobj=output,mode='w:gz') as archive:
        for name,body in entries:
            info=tarfile.TarInfo(name);info.size=len(body)
            archive.addfile(info,io.BytesIO(body))
    return output.getvalue()


class RelocationTests(unittest.TestCase):
    def deb(self,path=None):
        name=path or packages.ORIGINAL.lstrip('/')+'/usr/bin/example'
        body=b'\x00\xff'+packages.ORIGINAL.encode()+b'/usr/lib\x00'
        return packages.ar_archive([('debian-binary',b'2.0\n'),
            ('control.tar.gz',tar([('control',b'Package: example\nVersion: 1\nArchitecture: aarch64\n'),
                                   ('md5sums',b'old\n')])),('data.tar.gz',tar([(name,body)]))])

    def test_binary_prefix_and_paths_and_md5_are_updated(self):
        target='/data/data/com.ai.codex/env'
        raw=packages.transform(self.deb(),target)
        members=dict(packages.ar_members(raw))
        with tarfile.open(fileobj=io.BytesIO(members['data.tar.gz'])) as archive:
            item=archive.getmembers()[0]
            self.assertEqual(item.name,target.lstrip('/')+'/usr/bin/example')
            body=archive.extractfile(item).read()
            self.assertIn(target.encode(),body)
            self.assertNotIn(packages.ORIGINAL.encode(),body)
        with tarfile.open(fileobj=io.BytesIO(members['control.tar.gz'])) as archive:
            sums=archive.extractfile('md5sums').read().decode()
        self.assertEqual(sums,hashlib.md5(body).hexdigest()+'  '+item.name+'\n')
        self.assertEqual(packages.transform(raw,target),raw)

    def test_rejects_outside_root_and_traversal(self):
        for name in ('etc/passwd',packages.ORIGINAL.lstrip('/')+'/../escape'):
            with self.subTest(name=name), self.assertRaises(ValueError):
                packages.transform(self.deb(name),'/data/data/com.ai.codex/env')

    def test_cannot_change_elf_offsets_by_lengthening_prefix(self):
        with self.assertRaises(ValueError): packages.transform(self.deb(),'/longer/prefix')

    def test_rejects_duplicate_ar_payload(self):
        raw=self.deb()
        bad=packages.ar_archive(list(packages.ar_members(raw))+[('data.tar.gz',b'other')])
        with self.assertRaises(ValueError): packages.transform(bad,'/data/data/com.ai.codex/env')


if __name__=='__main__': unittest.main()
