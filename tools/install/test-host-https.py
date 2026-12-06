"""Run the existing private-cache/HTTPS fixture on a full, ordinary-user Linux JDK."""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

ROOT=Path(__file__).resolve().parents[2]


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--junit',type=Path,required=True)
    parser.add_argument('--hamcrest',type=Path,required=True)
    args=parser.parse_args()
    if os.name!='posix' or os.getuid()==0: raise RuntimeError('Run as an ordinary Linux user')
    cp=os.pathsep.join(str(path.resolve(strict=True)) for path in (args.junit,args.hamcrest))
    def run(*argv): subprocess.run(list(map(str,argv)),check=True)
    with tempfile.TemporaryDirectory(prefix='codex-https-tests-') as name:
        work=Path(name);classes=work/'classes';classes.mkdir()
        keytool=shutil.which('keytool');javac=shutil.which('javac');java=shutil.which('java')
        if not all((keytool,javac,java)): raise RuntimeError('Set PATH to a full JDK')
        for name in ('server','foreign'):
            run(keytool,'-genkeypair','-alias','test','-keyalg','RSA','-keysize','2048',
                '-keystore',work/(name+'.p12'),'-storetype','PKCS12','-storepass','codex-test-only',
                '-keypass','codex-test-only','-dname','CN=localhost','-ext','SAN=dns:localhost',
                '-validity','2','-noprompt')
        run(keytool,'-exportcert','-alias','test','-keystore',work/'server.p12','-storepass','codex-test-only','-file',work/'server.cer')
        run(keytool,'-importcert','-alias','server','-keystore',work/'trust.p12','-storetype','PKCS12',
            '-storepass','codex-test-only','-file',work/'server.cer','-noprompt')
        run(javac,'--release','17','--add-modules','jdk.httpserver','-cp',cp,'-d',classes,
            ROOT/'android/app/src/main/java/com/ai/codex/install/TrustedHttpsArtifact.java',
            ROOT/'android/app/src/test/java/com/ai/codex/install/TrustedHttpsArtifactTest.java')
        run(java,'--add-modules','jdk.httpserver','-Djavax.net.ssl.trustStore='+str(work/'trust.p12'),
            '-Djavax.net.ssl.trustStorePassword=codex-test-only','-Dcodex.test.keyStore='+str(work/'server.p12'),
            '-Dcodex.test.untrustedKeyStore='+str(work/'foreign.p12'),'-cp',str(classes)+os.pathsep+cp,
            'org.junit.runner.JUnitCore','com.ai.codex.install.TrustedHttpsArtifactTest')


if __name__=='__main__': main()
