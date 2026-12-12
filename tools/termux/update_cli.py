"""Check or switch the embedded CLI on an initialized 1.0.0.5 debug install via ADB."""
import argparse
import hashlib
import os
from pathlib import Path
import secrets
import shlex
import subprocess
import sys
import tempfile
import urllib.request

from package_runtime import ar_members

PACKAGE = 'com.ai.codex'
PREFIX = '/data/data/com.ai.codex/env/usr'
DEB = 'https://packages.termux.dev/apt/termux-main/pool/main/c/codex/codex_0.177.1_aarch64.deb'
# Termux main/binary-aarch64 Packages, verified against the signed InRelease.
SIZE = 87834636
SHA256 = '07666586bfd459d47c120bf3bd8def3e19968da2a2c397f8fab6f3acb2ba29b0'


def payload(path):
    if path is None:
        with urllib.request.urlopen(DEB, timeout=90) as response:
            data = response.read(SIZE + 1)
    else:
        with path.open('rb') as source:
            data = source.read(SIZE + 1)
    if len(data) != SIZE or hashlib.sha256(data).hexdigest() != SHA256:
        raise ValueError('Unexpected Termux codex package size or SHA-256')
    return dict(ar_members(data))['data.tar.xz']


def main():
    parser = argparse.ArgumentParser(description=__doc__ + ' Default: read-only check.')
    parser.add_argument('-s', '--serial', help='ADB device, required if more than one is connected')
    action = parser.add_mutually_exclusive_group()
    action.add_argument('--apply', action='store_true', help='install the pinned 0.177.1 pair')
    action.add_argument('--rollback', action='store_true', help='restore 0.175.0 from the installed APK')
    parser.add_argument('--deb', type=Path, help='local copy of the pinned package for --apply')
    args = parser.parse_args()
    if args.deb and not args.apply:
        parser.error('--deb requires --apply')

    adb = [os.environ.get('ADB', 'adb')]
    serial = args.serial or subprocess.check_output(adb + ['get-serialno'], text=True).strip()
    if not serial or serial == 'unknown':
        raise RuntimeError('Connect one authorized device or select it with -s')
    adb += ['-s', serial]
    worker = Path(__file__).with_name('cli_transaction.py').read_bytes()

    def run(action, extra=''):
        command = (f'run-as {PACKAGE} env PREFIX={PREFIX} LD_LIBRARY_PATH={PREFIX}/lib '
                   f'/system/bin/linker64 {PREFIX}/bin/python3.14 -I -B - {action} {extra}')
        return subprocess.check_output(adb + ['shell', '-T', command], input=worker).decode().strip()

    state = run('check')
    print('Installed CLI:', state, flush=True)
    if not (args.apply or args.rollback):
        return
    if state == ('0.177.1' if args.apply else '0.175.0'):
        return
    if args.apply and state != '0.175.0':
        raise ValueError('Expected 0.175.0; use --rollback for a mixed installation')
    run('preflight')
    if args.rollback:
        result = subprocess.check_output(adb + ['shell', 'pm', 'path', PACKAGE], text=True)
        paths = [s.removeprefix('package:') for s in result.splitlines() if s.endswith('/base.apk')]
        if len(paths) != 1:
            raise RuntimeError('Cannot identify a unique installed base APK')
        print(run('rollback', shlex.quote(paths[0])))
        return

    # Only the public compressed payload crosses shell storage. The worker receives
    # the already-open file descriptor, and authenticates a private copy before use.
    remote = '/data/local/tmp/codex-cli-' + secrets.token_hex(12) + '.xz'
    with tempfile.TemporaryDirectory() as temp:
        archive = Path(temp) / 'data.tar.xz'
        archive.write_bytes(payload(args.deb))
        try:
            subprocess.run(adb + ['push', str(archive), remote], check=True)
            print(run('apply', '3<' + remote))
        finally:
            subprocess.run(adb + ['shell', 'rm', '-f', remote], check=True)


if __name__ == '__main__':
    try:
        main()
    except (OSError, RuntimeError, ValueError, subprocess.CalledProcessError) as error:
        sys.exit(str(error) if not isinstance(error, subprocess.CalledProcessError) else
                 'ADB operation failed. Check the error above and rerun without flags to inspect.')
