"""Exercise both PTY ends with a real interactive shell and the Java bridge's framing."""
import os
import select
import socket
import struct
import sys
import subprocess
import tempfile
import threading
import time
import unittest
from pathlib import Path
import terminal as term


class TerminalTests(unittest.TestCase):
    def test_cwd_unicode_resize_interrupt_and_shell_exit(self):
        import json
        import pty
        import uuid
        name='codex-termux-'+uuid.uuid4().hex
        secret='a'*64
        def exact(fd,n):
            b=b''
            while len(b)<n:
                part=fd.recv(n-len(b))
                if not part:raise EOFError
                b+=part
            return b
        with tempfile.TemporaryDirectory() as d,socket.socket(socket.AF_UNIX) as listener:
            listener.bind('\0'+name);listener.listen(1)
            project=Path(d)/'中文 项目';project.mkdir()
            # A test-only server models LocalSocket and substitutes host bash for the Android linker.
            errors=[]
            def serve():
                try:
                    with listener.accept()[0] as s:
                        r=json.loads(exact(s,struct.unpack('!I',exact(s,4))[0]))
                        self.assertEqual((r['cwd'],r['token'],r['schema']),(str(project),secret,'codex.termux.terminal.v1'))
                        cmd=[sys.executable,'-B','-c',"import sys;sys.path.insert(0,sys.argv[1]);import terminal;sys.exit(terminal.native(['/bin/bash','--norc','-i']))",str(Path(term.__file__).parent)]
                        with subprocess.Popen(cmd,stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,
                                cwd=project,env={**os.environ,'PS1':'test-ready> ','TERM':'dumb','LC_ALL':'C.UTF-8'}) as child:
                            while True:
                                ready,_,_=select.select([s,child.stdout],[],[],10)
                                if not ready:child.kill();raise TimeoutError('PTY ready')
                                if s in ready:
                                    tag,n=term.FRAME.unpack(exact(s,5));self.assertEqual(tag,0)
                                    child.stdin.write(exact(s,n));child.stdin.flush()
                                if child.stdout in ready:
                                    data=os.read(child.stdout.fileno(),65536)
                                    if not data:break
                                    s.sendall(term.FRAME.pack(1,len(data))+data)
                            s.sendall(term.FRAME.pack(3,4)+struct.pack('!i',child.wait(5)))
                except Exception as error:errors.append(error)
            server=threading.Thread(target=serve,daemon=True);server.start()
            master,slave=pty.openpty()
            env={**os.environ,'CODEX_TERMUX_SOCKET':name,'CODEX_TERMUX_TOKEN':secret,'CODEX_TERMUX_GUEST_TMP':'/tmp'}
            term.window(slave,term.SIZE.pack(24,80));output=b''
            def until(mark):
                nonlocal output
                deadline=time.monotonic()+10
                while mark not in output:
                    if time.monotonic()>deadline:raise AssertionError((mark,output))
                    if select.select([master],[],[],0.2)[0]:output+=os.read(master,8192)
                output=output.split(mark,1)[1]
            try:
                with subprocess.Popen([sys.executable,'-B',term.__file__],cwd=project,env=env,stdin=slave,stdout=slave,stderr=slave) as shell:
                    try:
                        until(b'test-ready> ');os.write(master,b'stty -echo\n');until(b'test-ready> ')
                        os.write(master,b'pwd; stty size\n');until(str(project).encode());until(b'24 80')
                        term.window(slave,term.SIZE.pack(35,109));time.sleep(.4)
                        os.write(master,"printf '手机终端\\n'; stty size\n".encode());until('手机终端'.encode());until(b'35 109')
                        os.write(master,b'sleep 60\n');time.sleep(.15);os.write(master,b'\x03echo interrupted-ok\n')
                        until(b'interrupted-ok');os.write(master,b'exit 7\n');self.assertEqual(shell.wait(6),7)
                    finally:
                        if shell.poll() is None:shell.kill()
            finally:
                os.close(master);os.close(slave);server.join(5)
            self.assertFalse(errors,errors)

if __name__=='__main__':unittest.main()
