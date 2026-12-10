#!/usr/bin/python3
"""Local Electron terminal. Its outer PTY displays a real PTY owned by Termux bash."""
import errno
import fcntl
import json
import os
import pty
import select
import signal
import socket
import struct
import sys
import termios
import tty

FRAME = struct.Struct('!BI')
SIZE = struct.Struct('!HH')


def write_all(fd, data):
    while data:
        data = data[os.write(fd, data):]


def packets(buf):
    while len(buf) >= FRAME.size:
        tag, length = FRAME.unpack_from(buf)
        if length > 65536:
            raise ValueError('Oversize terminal frame')
        if len(buf) < FRAME.size + length:
            break
        data = bytes(buf[FRAME.size:FRAME.size + length])
        del buf[:FRAME.size + length]
        yield tag, data


def window(fd, data):
    rows, cols = SIZE.unpack(data)
    if rows and cols:
        fcntl.ioctl(fd, termios.TIOCSWINSZ, struct.pack('HHHH', rows, cols, 0, 0))


def native(argv):
    # Set the initial size before starting bash, including its first prompt.
    first = sys.stdin.buffer.raw.read
    dims = bytearray()
    while len(dims) < SIZE.size:
        data = first(SIZE.size - len(dims))
        if not data:
            return 1
        dims.extend(data)
    pid, master = pty.fork()
    if pid == 0:
        try:
            window(0, dims)
            os.execve(argv[0], argv, os.environ)
        finally:
            os._exit(127)
    def stop(*_):
        raise SystemExit(129)
    signal.signal(signal.SIGTERM, stop)
    pending = bytearray()
    try:
        while True:
            ready, _, _ = select.select([0, master], [], [])
            if master in ready:
                try:
                    data = os.read(master, 32768)
                except OSError as ex:
                    if ex.errno != errno.EIO: raise
                    data = b''
                if not data: break
                write_all(1, data)
            if 0 in ready:
                data = os.read(0, 32768)
                if not data: break
                pending.extend(data)
                for tag, body in packets(pending):
                    if tag == 0: write_all(master, body)
                    elif tag == 1: window(master, body)
                    else: raise ValueError('Unknown PTY input')
    finally:
        os.close(master)
        try: os.kill(pid, signal.SIGHUP)
        except ProcessLookupError: pass
    code = os.waitstatus_to_exitcode(os.waitpid(pid, 0)[1])
    return code if code >= 0 else 128 - code


def guest():
    env = os.environ
    name, token = env['CODEX_TERMUX_SOCKET'], env['CODEX_TERMUX_TOKEN']
    if not name.startswith('codex-termux-') or len(token) != 64: raise ValueError('Invalid terminal endpoint')
    cwd = os.getcwd()
    if cwd == '/sdcard' or cwd.startswith('/sdcard/'):
        cwd = env.get('CODEX_TERMUX_SHARED_STORAGE', '/sdcard') + cwd[7:]
    elif cwd == '/tmp' or cwd.startswith('/tmp/'):
        cwd = env['CODEX_TERMUX_GUEST_TMP'] + cwd[4:]
    elif not cwd.startswith(('/data/', '/storage/')):
        cwd = os.path.join(env['CODEX_TERMUX_GUEST_ROOT'], cwd.lstrip('/'))
    request = json.dumps(dict(schema='codex.termux.terminal.v1', token=token, cwd=cwd, args=[])).encode()
    with socket.socket(socket.AF_UNIX) as peer:
        peer.connect('\0'+name)
        peer.sendall(struct.pack('!I', len(request))+request)
        def forward(data): peer.sendall(FRAME.pack(0, len(data))+data)
        def dimensions():
            cols, rows = os.get_terminal_size(0)
            return SIZE.pack(rows or 24, cols or 80)
        last = dimensions()
        forward(last)
        saved = termios.tcgetattr(0)
        buf = bytearray()
        try:
            tty.setraw(0)
            while True:
                ready, _, _ = select.select([0, peer], [], [], 0.25)
                size = dimensions()
                if size != last:
                    forward(FRAME.pack(1, len(size))+size); last=size
                if peer in ready:
                    data = peer.recv(32768)
                    if not data: return 1
                    buf.extend(data)
                    for kind, body in packets(buf):
                        if kind in (1, 2): write_all(kind, body)
                        elif kind == 3: return struct.unpack('!i', body)[0]
                        else: raise ValueError('Unknown terminal response')
                if 0 in ready:
                    data = os.read(0, 16384)
                    if not data: return 0
                    forward(FRAME.pack(0, len(data))+data)
        finally:
            termios.tcsetattr(0, termios.TCSANOW, saved)


if __name__ == '__main__':
    try:
        if sys.argv[1:] == ['--host-pty']:
            os.environ['TERMUX_EXEC__PROC_SELF_EXE'] = os.environ['SHELL']
            sys.exit(native(['/system/bin/linker64', os.environ['SHELL'], '-i']))
        sys.exit(guest())
    except (OSError, KeyError, ValueError) as error:
        print('Termux 终端无法连接：'+str(error), file=sys.stderr)
        sys.exit(1)
