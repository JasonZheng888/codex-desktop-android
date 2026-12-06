"""Package a pristine desktop tree for updates; full APKs reuse its image copy."""
import argparse
import gzip
import hashlib
import json
from pathlib import Path
import tarfile


def build(source, assets, version):
    destination = assets / 'desktop-client'
    destination.mkdir(parents=True, exist_ok=True)
    archive = destination / 'client.tgz'
    # The extractor installs this archive as a standalone usr/lib/chatgpt tree.
    paths = [source, *sorted(source.rglob('*'))]
    with archive.open('wb') as raw, gzip.GzipFile(fileobj=raw, mode='wb', filename='', mtime=0, compresslevel=6) as zipped, \
            tarfile.open(fileobj=zipped, mode='w|') as output:
        for path in paths:
            info = output.gettarinfo(str(path), arcname=path.relative_to(source).as_posix())
            info.mode = 0o700 if path == source else (0o755 if info.mode & 0o111 else 0o644)
            info.uid = info.gid = info.mtime = 0
            info.uname = info.gname = ''
            info.pax_headers = {}
            if info.isfile():
                with path.open('rb') as data: output.addfile(info, data)
            elif info.isdir() or info.issym(): output.addfile(info)
            else: raise ValueError('Unsupported desktop member: ' + str(path))
    payload = sum(path.stat().st_size for path in paths if path.is_file() and not path.is_symlink())
    with archive.open('rb') as stream: digest = hashlib.file_digest(stream, 'sha256').hexdigest()
    with gzip.open(archive) as stream:
        tar_bytes = 0
        while chunk := stream.read(1024 * 1024): tar_bytes += len(chunk)
    descriptor = {'schema':'codex.desktop.payload.v1', 'architecture':'arm64', 'version':version,
        'sha256':digest, 'compressedBytes':archive.stat().st_size, 'payloadBytes':payload,
        'maxTarBytes':tar_bytes, 'members':len(paths)}
    (destination / 'manifest.json').write_text(json.dumps(descriptor,sort_keys=True)+'\n',encoding='utf-8')
    return descriptor


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--source', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--version', required=True)
    args = parser.parse_args()
    print(json.dumps(build(args.source,args.output,args.version)))
