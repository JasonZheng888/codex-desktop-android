"""Device half of update_cli.py. Run by the embedded Python under the app UID."""
import hashlib
import json
import mmap
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tarfile
import tempfile
import zipfile

ROOT = '/data/data/com.ai.codex/env'
ORIGINAL = b'/data/data/com.termux/files'
MANIFEST = '2797cdd37ac152bc09e29ae793b274fb4917a9cfb364552f93f7499f5f0aa718'
PAYLOAD = 'c9f54864d291003ee7494f30b27ef1b4416c0b24425de25f72c56d4b2b7a9560'
PROGRAMS = ('usr/bin/codex', 'usr/bin/codex-code-mode-host')
STATUS = 'usr/var/lib/dpkg/status'
STOCK, UPDATE = '0.175.0', '0.177.1'
# SHA-256 of each relocated program and the single codex paragraph (no trailing LF).
DIGESTS = {
    STOCK: ('7b2b67a80a9ae676be5884a0967a6926b0b657bf534c97f8549b06a128f6b598',
            '7ab436b9e8bf314fcf228d1cd6eb52d3d915a120abf929d2289bafde952e7fef',
            'be9387e9fe668b82415bd33d1daff8280a1397e67df060cd554ddcf62db96206'),
    UPDATE: ('2e20a662b0193c7d0072ad8e92bc1aecfa9aa3afc5f13ae82ea775a0a6a8c8fc',
             'c29d2a7fa7a322564cd570f805d073a07954ebf2851479c05a1ec85c109ac05d',
             'bd0ad79c52e4f8e3938dcce75b52a477f8ad7a06da84a48a2b4a036bbb7a064b'),
}
SIZES = {STOCK: b'336460', UPDATE: b'343612'}


def digest(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def inspect(root):
    for name in (*PROGRAMS, STATUS):
        path = root / name
        if path.resolve() != path or not path.is_file():
            raise ValueError('Missing or redirected runtime file: ' + name)
    if (root / STATUS).stat().st_size > 32 * 1024 * 1024:
        raise ValueError('Unexpected dpkg database size')
    records = (root / STATUS).read_bytes().split(b'\n\n')
    matches = [i for i, row in enumerate(records) if b'Package: codex' in row.splitlines()]
    if len(matches) != 1:
        raise ValueError('Expected one installed codex record')
    index = matches[0]
    hashes = [digest(root / name) for name in PROGRAMS]
    hashes.append(hashlib.sha256(records[index].rstrip(b'\n')).hexdigest())
    versions = []
    for i, value in enumerate(hashes):
        version = next((v for v, pinned in DIGESTS.items() if pinned[i] == value), None)
        if not version:
            raise ValueError('Unrecognized CLI file or package record; refusing to overwrite')
        versions.append(version)
    return versions, records, index


def stage_programs(archive, stage, target):
    prefix = '' if target == STOCK else ORIGINAL.decode().lstrip('/') + '/'
    expected = {prefix + p: h for p, h in zip(PROGRAMS, DIGESTS[target])}
    found = set()
    for item in archive:
        name = item.name.removeprefix('./')
        if name not in expected:
            continue
        path = stage / Path(name).name
        if not item.isfile() or not 0 < item.size <= 512 * 1024 * 1024 or path in found:
            raise ValueError('Unexpected CLI archive entry')
        with path.open('x+b') as out:
            shutil.copyfileobj(archive.extractfile(item), out, 1024 * 1024)
            out.flush()
            with mmap.mmap(out.fileno(), 0) as data:
                start = 0
                while (pos := data.find(ORIGINAL, start)) >= 0:
                    start = pos + len(ORIGINAL)
                    data[pos:start] = ROOT.encode()
                data.flush()
            os.chmod(path, 0o755)
            os.fsync(out.fileno())
        if digest(path) != expected[name]:
            raise ValueError('Relocated CLI checksum mismatch')
        found.add(path)
        if len(found) == len(PROGRAMS):
            return
    raise ValueError('Incomplete CLI pair')


def prepare(stage, target):
    if target == STOCK:
        with zipfile.ZipFile(sys.argv[2]) as apk:
            if hashlib.sha256(apk.read('assets/termux-runtime/manifest.json')).hexdigest() != MANIFEST:
                raise ValueError('Installed APK does not match the supported runtime')
            with apk.open('assets/termux-runtime/runtime.tgz') as source, \
                    tarfile.open(fileobj=source, mode='r|gz') as archive:
                stage_programs(archive, stage, target)
    else:
        with os.fdopen(3, 'rb') as source, tempfile.TemporaryFile(dir=stage) as private:
            if os.fstat(source.fileno()).st_size != 87834020:
                raise ValueError('Invalid payload size')
            shutil.copyfileobj(source, private, 1024 * 1024)
            private.seek(0)
            if hashlib.file_digest(private, 'sha256').hexdigest() != PAYLOAD:
                raise ValueError('Invalid payload digest')
            private.seek(0)
            with tarfile.open(fileobj=private, mode='r|xz') as archive:
                stage_programs(archive, stage, target)
    out = subprocess.check_output(['/system/bin/linker64', str(stage / 'codex'), '--version'],
                                  env=dict(os.environ, HOME=str(stage), CODEX_HOME=str(stage)),
                                  text=True, timeout=20)
    if out.strip() != 'codex-cli ' + target:
        raise ValueError('Staged CLI failed the version check')


def require_idle():
    # Also catch detached CLI workers and package managers. Do not read command lines.
    with subprocess.Popen(['/system/bin/ps', '-A', '-o', 'UID,PID'],
                          stdout=subprocess.PIPE, text=True) as ps:
        rows = ps.communicate(timeout=10)[0].splitlines()
    if ps.returncode or not rows or rows[0].split() != ['UID', 'PID']:
        raise RuntimeError('Cannot verify running processes')
    ours = {int(pid) for uid, pid in (line.split() for line in rows[1:]) if int(uid) == os.getuid()}
    if os.getpid() not in ours:
        raise RuntimeError('Cannot verify app UID')
    if ours - {ps.pid, os.getpid()}:
        raise RuntimeError('Finish tasks, stop Codex in Android app settings and retry')


def switch(root, target):
    versions, records, index = inspect(root)
    if versions == [target] * 3:
        return
    if len(set(versions)) != 1 and target != STOCK:
        raise ValueError('Interrupted update; use --rollback first')
    require_idle()
    with tempfile.TemporaryDirectory(prefix='.cli-', dir=root) as tmp:
        stage = Path(tmp)
        prepare(stage, target)
        old = versions[-1]
        status = records[index].replace(b'Version: ' + old.encode(), b'Version: ' + target.encode())
        status = status.replace(b'Installed-Size: ' + SIZES[old], b'Installed-Size: ' + SIZES[target])
        if hashlib.sha256(status.rstrip(b'\n')).hexdigest() != DIGESTS[target][-1]:
            raise ValueError('Unexpected package metadata change')
        fresh = stage / 'status'
        with fresh.open('xb') as out:
            out.write(b'\n\n'.join(records[:index] + [status] + records[index + 1:]))
            out.flush()
            os.chmod(fresh, (root / STATUS).stat().st_mode & 0o777)
            os.fsync(out.fileno())

        paths = [root / name for name in (*PROGRAMS, STATUS)]
        for path in paths:
            # Android's embedded Python does not expose os.link.
            shutil.copy(path, stage / ('old-' + path.name))
        if inspect(root) != (versions, records, index):
            raise RuntimeError('The installed runtime changed during staging')
        require_idle()
        changed = []
        try:
            for path in paths:
                os.replace(stage / path.name, path)
                changed.append(path)
            if inspect(root)[0] != [target] * 3:
                raise RuntimeError('Installation verification failed')
        except BaseException:
            for path in reversed(changed):
                os.replace(stage / ('old-' + path.name), path)
            raise


def main(action):
    import fcntl
    receipt = json.loads(Path('files/termux-runtime-installed.json').read_bytes())
    root = Path('env').absolute()
    if (root.resolve() != root or not root.samefile(ROOT) or receipt.get('root') != ROOT
            or receipt.get('manifestSha256') != MANIFEST or receipt.get('backend') != 'termux'):
        raise ValueError('Requires the initialized primary-user 1.0.0.5 Termux runtime')
    if action == 'check':
        versions = inspect(root)[0]
        print(versions[0] if len(set(versions)) == 1 else 'mixed; use --rollback')
    elif action == 'preflight':
        require_idle()
    else:
        lock = os.open(root, os.O_RDONLY)
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            target = {'apply': UPDATE, 'rollback': STOCK}[action]
            switch(root, target)
            print('Verified CLI', target)
        finally:
            os.close(lock)


if __name__ == '__main__':
    try:
        main(sys.argv[1])
    except (OSError, RuntimeError, ValueError, subprocess.SubprocessError) as error:
        sys.exit(str(error))
