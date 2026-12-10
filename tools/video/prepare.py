"""Build the private ARM64 Debian driver and the Android MediaCodec service from pinned public inputs."""
import argparse
import gzip
import hashlib
import io
import json
from pathlib import Path
import shutil
import subprocess
import tarfile

DAEMON_COMMIT = '8b3bb8dc87c6f018817da731d5642c644a13d39d'
MESA_SHA = '138fe238957512eeeffaff09035190462cf23cc65f6185bd50b0a5005dac9370'
MESA_COMMIT = '406c855703729224ee9eb2cbe9334f687167f99d'
EGL_SHA = 'b663ad1777df7ed8e320f897bbf678c2baef67f5458fe4a43195ac9b444c7afb'


def sha(path):
    with path.open('rb') as source:
        return hashlib.file_digest(source, 'sha256').hexdigest()


def prepare(args):
    if sha(args.mesa) != MESA_SHA or sha(args.egl_deb) != EGL_SHA:
        raise ValueError('Unexpected Debian trixie Mesa/EGL input')
    def git(*command):
        return subprocess.check_output(['git', '-c', 'safe.directory=' + str(args.upstream),
                                        '-C', args.upstream, *command])
    if git('rev-parse', 'HEAD').decode().strip() != DAEMON_COMMIT:
        raise ValueError('Unexpected termux-va source revision')
    assets = args.output / 'assets/termux-va'
    notice = assets / 'upstream/termux-va'
    native = args.output / 'jni/arm64-v8a'
    notice.mkdir(parents=True, exist_ok=True)
    native.mkdir(parents=True, exist_ok=True)
    # Build from the pinned Git objects and ship the corresponding source with the APK.
    for name in ['LICENSE', 'common/tva_protocol.h', 'daemon/termux-va.c', 'tools/tva-probe.c', 'scripts/build-ndk.sh']:
        target = notice / name
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(git('show', DAEMON_COMMIT + ':' + name))
    mesa_notices = assets/'upstream/mesa'
    catalog = subprocess.check_output(['git','-c','safe.directory='+str(args.mesa_source),'-C',args.mesa_source,
        'ls-tree','-r',MESA_COMMIT,'--','licenses','docs/license.rst','src/gallium/frontends/va/tva_protocol.h'],text=True)
    for row in catalog.splitlines():
        meta,name=row.split('\t',1)
        data=(args.mesa_source/name).read_bytes()
        if hashlib.sha1(b'blob '+str(len(data)).encode()+b'\0'+data).hexdigest()!=meta.split()[2]:
            raise ValueError('Unverified Mesa source: '+name)
        if name.endswith('/tva_protocol.h'):
            if data!=(notice/'common/tva_protocol.h').read_bytes():raise ValueError('Mismatched decoder protocol')
        else:
            dest=mesa_notices/name; dest.parent.mkdir(parents=True,exist_ok=True); dest.write_bytes(data)
    cc = args.sdk / 'ndk/29.0.14206865/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android29-clang'
    for program, source, libs in [('termux-va', 'daemon/termux-va.c', ['-lmediandk','-llog','-landroid']),
                                  ('tva-probe', 'tools/tva-probe.c', [])]:
        subprocess.run([cc, '-O2', '-std=c11', '-I', notice/'common', '-Wl,-z,max-page-size=16384',
                        notice/source, '-o', native/('lib'+program+'.so'), *libs], check=True)
    # The upstream GNU tar is not the POSIX image format accepted on Android.
    driver = assets/'driver.tgz'
    with tarfile.open(args.mesa) as archive, driver.open('wb') as output, \
            gzip.GzipFile(filename='',fileobj=output,mode='wb',mtime=0,compresslevel=6) as gz, \
            tarfile.open(fileobj=gz,mode='w|',format=tarfile.USTAR_FORMAT) as bundle:
        trees = ('usr/lib/aarch64-linux-gnu','usr/share/drirc.d','usr/share/vulkan/icd.d')
        entries = []
        for original in archive:
            name = original.name.removeprefix('./')
            if name != '.' and not any(name == t or name.startswith(t+'/') or t.startswith(name+'/') for t in trees):
                continue
            if not (original.isdir() or original.isfile() or original.issym()):
                raise ValueError('Unsupported driver archive entry: '+name)
            member = tarfile.TarInfo(name)
            member.mode,member.type,member.size,member.linkname = original.mode,original.type,original.size,original.linkname
            entries.append(member)
            body=archive.extractfile(original) if original.isfile() else None
            if name=='usr/share/vulkan/icd.d/freedreno_icd.aarch64.json':
                descriptor=json.load(body)
                if descriptor['ICD']['library_path']!='/usr/lib/aarch64-linux-gnu/libvulkan_freedreno.so':
                    raise ValueError('Unexpected Turnip library path')
                descriptor['ICD']['library_path']='/opt/termux-va'+descriptor['ICD']['library_path']
                content=json.dumps(descriptor).encode();member.size=len(content);body=io.BytesIO(content)
            bundle.addfile(member,body)
        # The Codex image has libGLdispatch and GLES, but lacks the EGL dispatch library.
        with tarfile.open(fileobj=io.BytesIO(subprocess.check_output(['dpkg-deb','--fsys-tarfile',args.egl_deb]))) as deb:
            for path in ('usr/lib/aarch64-linux-gnu/libEGL.so.1','usr/lib/aarch64-linux-gnu/libEGL.so.1.1.0'):
                original=deb.getmember('./'+path)
                member=tarfile.TarInfo(path)
                member.mode,member.type,member.size,member.linkname=original.mode,original.type,original.size,original.linkname
                bundle.addfile(member,deb.extractfile(original) if member.isfile() else None);entries.append(member)
            copyright=deb.getmember('./usr/share/doc/libegl1/copyright')
            if copyright.isfile():(assets/'upstream/libegl1-copyright').write_bytes(deb.extractfile(copyright).read())
        vendor=json.dumps({'file_format_version':'1.0.0','ICD':{'library_path':'/opt/termux-va/usr/lib/aarch64-linux-gnu/libEGL_mesa.so.0'}}).encode()
        member=tarfile.TarInfo('egl-vendor.json');member.size=len(vendor);member.mode=0o644
        bundle.addfile(member,io.BytesIO(vendor));entries.append(member)
    if not any(m.name.endswith('/termuxva_drv_video.so') and m.issym() for m in entries):
        raise ValueError('Missing termuxva VA driver')
    spec = dict(sha256=sha(driver),compressedBytes=driver.stat().st_size,
                payloadBytes=sum(m.size for m in entries if m.isfile()),members=len(entries))
    with gzip.open(driver) as raw:
        spec['maxTarBytes'] = sum(len(block) for block in iter(lambda: raw.read(1024*1024), b''))
    (assets/'driver.json').write_text(json.dumps(spec))
    (assets/'upstream/sources.txt').write_text('Termux:VA (GPL-3.0) https://github.com/lfdevs/termux-va/commit/'+DAEMON_COMMIT+
        '\nMesa for Android Container https://github.com/lfdevs/mesa-for-android-container/commit/'+MESA_COMMIT+
        '\nDebian Trixie ARM64 release archive SHA-256 '+MESA_SHA+
        '\nDebian libegl1 1.7.0-1+b2 ARM64 SHA-256 '+EGL_SHA+'\n')

if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ('sdk','upstream','mesa-source','mesa','egl-deb','output'):
        parser.add_argument('--'+key,type=Path,required=True)
    prepare(parser.parse_args())
