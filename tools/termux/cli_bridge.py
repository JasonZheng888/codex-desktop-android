#!/usr/bin/python3
"""Forward a desktop CLI invocation to the Android-owned Termux CLI process.

No JSON-RPC tool messages, approval decisions, commands or file operations are
interpreted here. stdout and stderr remain separate binary streams.
"""
import json
import os
import signal
import socket
import struct
import sys
import threading

MAX_FRAME = 65536


def physical_cwd(cwd, env):
    """Translate desktop-only working directories before crossing into Android."""
    if cwd == '/tmp' or cwd.startswith('/tmp/'):
        base = env.get('CODEX_TERMUX_GUEST_TMP')
        relative = cwd[len('/tmp'):].lstrip('/')
    elif not cwd.startswith(('/data/', '/sdcard', '/storage/', '/system/', '/apex/')):
        base = env.get('CODEX_TERMUX_GUEST_ROOT')
        relative = cwd.lstrip('/')
    else:
        return cwd
    return os.path.join(base, relative) if base else cwd


def read_exact(stream, length):
    result = bytearray()
    while len(result) < length:
        block = stream.recv(length - len(result))
        if not block:
            raise EOFError('Termux CLI transport disconnected')
        result.extend(block)
    return bytes(result)


def main(args=None):
    name = os.environ['CODEX_TERMUX_SOCKET']
    token = os.environ['CODEX_TERMUX_TOKEN']
    if not name.startswith('codex-termux-') or len(token) != 64:
        raise ValueError('Invalid embedded Termux endpoint')
    connection = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    connection.connect('\0' + name)
    header = json.dumps({'schema': 'codex.termux.stdio.v1', 'token': token,
                         'args': sys.argv[1:] if args is None else args,
                         'cwd': physical_cwd(os.getcwd(), os.environ), 'env': dict(os.environ)},
                        ensure_ascii=False).encode()
    if len(header) > MAX_FRAME:
        raise ValueError('CLI launch environment exceeds bound')
    connection.sendall(struct.pack('!I', len(header)) + header)
    writing = threading.Lock()

    def send(kind, data=b''):
        with writing:
            connection.sendall(struct.pack('!BI', kind, len(data)) + data)

    def feed():
        try:
            while True:
                block = os.read(sys.stdin.fileno(), MAX_FRAME)
                send(0, block)
                if not block:
                    return
        except OSError:
            pass

    def stop(_signal, _frame):
        try:
            send(4)
        except OSError:
            pass

    signal.signal(signal.SIGTERM, stop)
    signal.signal(signal.SIGINT, stop)
    threading.Thread(target=feed, daemon=True).start()
    try:
        while True:
            kind, length = struct.unpack('!BI', read_exact(connection, 5))
            if length > MAX_FRAME:
                raise ValueError('CLI response frame exceeds bound')
            data = read_exact(connection, length)
            if kind in (1, 2):
                output = sys.stdout.buffer if kind == 1 else sys.stderr.buffer
                output.write(data)
                output.flush()
            elif kind == 3 and length == 4:
                return struct.unpack('!i', data)[0]
            else:
                raise ValueError('Unknown CLI response frame')
    finally:
        connection.close()


if __name__ == '__main__':
    try:
        raise SystemExit(main())
    except (OSError, EOFError, ValueError, KeyError) as error:
        print('Embedded Termux CLI unavailable: ' + str(error), file=sys.stderr)
        raise SystemExit(70)
