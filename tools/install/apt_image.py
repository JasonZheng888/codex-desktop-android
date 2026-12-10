"""Omit regenerable Debian APT data from an offline image, never its configuration or dpkg state."""
import hashlib
from pathlib import Path
import re


def prune(root):
    root = Path(root).resolve(strict=True)
    cache, lists = root / 'var/cache/apt', root / 'var/lib/apt/lists'
    candidates = []
    for directory in (cache, lists):
        if directory.resolve() != directory:
            raise ValueError('Unexpected APT directory symlink')
    candidates.extend(cache / n for n in ('pkgcache.bin', 'srcpkgcache.bin'))
    if lists.is_dir():
        candidates.extend(p for p in lists.iterdir() if re.search(
            r'_(?:InRelease|Release(?:\.gpg)?|Packages|Sources|Translation-[\w@.-]+)(?:\.(?:lz4|gz|xz|bz2|zst))?$', p.name))
    omitted = []
    for p in sorted(candidates):
        if p.is_symlink() or not p.is_file():
            continue
        with p.open('rb') as stream:
            digest = hashlib.file_digest(stream, 'sha256').hexdigest()
        omitted.append(dict(path=p.relative_to(root).as_posix(), bytes=p.stat().st_size, sha256=digest))
        p.unlink()
    return omitted
