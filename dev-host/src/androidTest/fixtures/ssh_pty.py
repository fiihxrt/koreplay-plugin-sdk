"""Loopback-only SSH PTY fixture for SshTerminalIntegrationTest (Python 3 + Paramiko).

Copy this file to %TEMP% and run `python ssh_pty.py`. It prints the commands for
one scheduled device. No adb operation is performed by the fixture itself.
`python ssh_pty.py --self-test` exercises the fixture without an Android device.
"""
import argparse
import base64
import hashlib
import hmac
import io
import secrets
import socket
import stat
import threading
from contextlib import contextmanager, suppress

import paramiko


class EventsSftp(paramiko.SFTPServerInterface):
    """Each transport can only read its own in-memory event journal."""

    def __init__(self, server, *args):
        super().__init__(server, *args)
        self.server = server

    def stat(self, path):
        attrs = paramiko.SFTPAttributes()
        if path == '/':
            attrs.st_mode = stat.S_IFDIR | 0o555
            attrs.st_size = 0
        elif path == '/events':
            attrs.st_mode = stat.S_IFREG | 0o444
            attrs.st_size = len(self.server.snapshot())
        else:
            return paramiko.SFTP_NO_SUCH_FILE
        return attrs

    lstat = stat

    def list_folder(self, path):
        if path != '/':
            return paramiko.SFTP_NO_SUCH_FILE
        attrs = self.stat('/events')
        attrs.filename = 'events'
        return [attrs]

    def open(self, path, flags, attr):
        if path != '/events':
            return paramiko.SFTP_NO_SUCH_FILE
        handle = paramiko.SFTPHandle(flags)
        handle.readfile = io.BytesIO(self.server.snapshot())
        return handle


class PtyServer(paramiko.ServerInterface):
    def __init__(self, password, sock):
        self.password = password
        self.sock = sock
        self.mode = None
        self.lock = threading.Lock()
        self.events = [f'connection {secrets.token_hex(8)}']
        self.ptys = set()

    def record(self, event):
        with self.lock:
            self.events.append(event)

    def snapshot(self):
        with self.lock:
            return ('\n'.join(self.events) + '\n').encode('ascii')

    def get_allowed_auths(self, username):
        return 'password'

    def check_auth_password(self, username, password):
        if username in ('pty', 'surface', 'reject', 'drop') and hmac.compare_digest(password, self.password):
            self.mode = username
            return paramiko.AUTH_SUCCESSFUL
        return paramiko.AUTH_FAILED

    def check_channel_request(self, kind, chanid):
        if kind == 'session':
            return paramiko.OPEN_SUCCEEDED
        return paramiko.OPEN_FAILED_ADMINISTRATIVELY_PROHIBITED

    def check_channel_pty_request(self, channel, term, width, height, pixelwidth, pixelheight, modes):
        self.record(f'pty {term.decode("ascii")} {width} {height} {pixelwidth} {pixelheight}')
        if self.mode == 'reject':
            self.record('pty-refused')
            return False
        self.ptys.add(channel.get_id())
        return True

    def check_channel_window_change_request(self, channel, width, height, pixelwidth, pixelheight):
        self.record(f'resize {width} {height} {pixelwidth} {pixelheight}')
        return True

    def check_channel_shell_request(self, channel):
        self.record(f'shell-request {channel.get_id()}')
        if channel.get_id() not in self.ptys:
            return False
        if self.mode == 'drop':
            # Break TCP before returning the SSH_MSG_CHANNEL_SUCCESS for the shell request.
            self.sock.shutdown(socket.SHUT_RDWR)
            return False
        self.record(f'shell {channel.get_id()}')
        threading.Thread(target=self.shell, args=(channel,), daemon=True).start()
        return True

    def shell(self, channel):
        # Deliberately no operating-system shell. Only echo and the tested subset of
        # a canonical line discipline are modeled. An actual SSH channel carries every byte.
        line = bytearray()
        try:
            channel.sendall(b'READY\r\n')
            while True:
                data = channel.recv(4096)
                if not data:
                    return
                self.record(f'rx {data.hex()}')
                for byte in data:
                    if byte == 3:
                        self.record(f'interrupt {line.hex()}')
                        line.clear()
                        channel.sendall(b'^C\r\nPROMPT\r\n')
                    elif byte == 4 and not line:
                        self.record('eof')
                        channel.sendall(b'EOF\r\n')
                        channel.send_exit_status(0)
                        return
                    elif byte in (4, 10, 13):
                        self.record(f'line {line.hex()}')
                        channel.sendall(b'\r\nREAD=' + bytes(line) + b'\r\n')
                        line.clear()
                    else:
                        line.append(byte)
                        channel.sendall(bytes([byte]))
                        if self.mode == 'surface' and byte == ord('!'):
                            # Paint the exact echoed line at a known position. xterm's reply
                            # proves it parsed and advanced over those UTF-8 display cells.
                            channel.sendall(b'\x1b[4;2H' + bytes(line) + b'\x1b[6n')
                            report = bytearray()
                            while not report.endswith(b'R') and len(report) < 32:
                                part = channel.recv(1)
                                if not part:
                                    return
                                report.extend(part)
                            self.record(f'cursor {report.hex()}')
        except (EOFError, OSError):
            # The test client can tear down a channel while unwinding a failed assertion.
            pass
        finally:
            channel.close()


class Fixture:
    def __init__(self):
        self.key = paramiko.ECDSAKey.generate()
        self.password = secrets.token_hex(16)
        self.listener = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        self.listener.bind(('127.0.0.1', 0))
        self.listener.listen()
        self.port = self.listener.getsockname()[1]
        self.pin = base64.b64encode(hashlib.sha256(self.key.asbytes()).digest()).decode().rstrip('=')

    def serve(self):
        while True:
            sock, _ = self.listener.accept()
            threading.Thread(target=self.connection, args=(sock,), daemon=True).start()

    def connection(self, sock):
        with sock, paramiko.Transport(sock) as transport:
            transport.add_server_key(self.key)
            transport.set_subsystem_handler('sftp', paramiko.SFTPServer, EventsSftp)
            server = PtyServer(self.password, sock)
            try:
                transport.start_server(server=server)
                # Retain strong references while Paramiko dispatches requests on its reader.
                channels = []
                while transport.is_active():
                    channel = transport.accept(0.5)
                    channels = [c for c in channels if not c.closed]
                    if channel is not None:
                        channels.append(channel)
            except (EOFError, OSError, paramiko.SSHException):
                pass

    def instructions(self):
        cls = 'com.koreplay.devhost.SshTerminalIntegrationTest'
        runner = 'com.koreplay.pluginstudio.test/androidx.test.runner.AndroidJUnitRunner'
        print(f'adb -s SERIAL reverse tcp:{self.port} tcp:{self.port}')
        print(f'adb -s SERIAL shell am instrument -w -e class {cls} -e ptyPort {self.port} '
              f'-e ptyPassword {self.password} -e ptyPin SHA256:{self.pin} {runner}')
        print(f'adb -s SERIAL reverse --remove tcp:{self.port}', flush=True)


@contextmanager
def client(fixture, mode):
    with socket.create_connection(('127.0.0.1', fixture.port), timeout=5) as sock:
        with paramiko.Transport(sock) as transport:
            transport.connect(hostkey=fixture.key, username=mode, password=fixture.password)
            yield transport


def self_test(fixture):
    def until(channel, marker):
        output = bytearray()
        while marker not in output:
            part = channel.recv(256)
            if not part:
                raise AssertionError(f'premature EOF waiting for {marker!r}: {output!r}')
            output.extend(part)

    for mode in ('pty', 'surface', 'reject', 'drop'):
        with client(fixture, mode) as transport, transport.open_sftp_client() as sftp:
            def events():
                with sftp.open('/events') as stream:
                    return stream.read().decode()

            before = events()
            for attempt in range(2 if mode == 'pty' else 1):
                with transport.open_session(timeout=5) as ch:
                    ch.settimeout(5)
                    try:
                        ch.get_pty('xterm-256color', 97, 41, 971, 617)
                        ch.invoke_shell()
                    except (EOFError, OSError, paramiko.SSHException):
                        if mode == 'reject':
                            assert 'pty-refused\n' in events() and 'shell-request ' not in events()
                            break
                        if mode == 'drop' and not transport.is_active():
                            break
                        raise
                    assert mode in ('pty', 'surface')
                    until(ch, b'READY\r\n')
                    if mode == 'surface':
                        ch.sendall('a雪!'.encode())
                        until(ch, b'\x1b[6n')
                        ch.sendall(b'\x1b[4;6R')  # Stand-in for xterm only in the host self-check.
                        ch.sendall(b'\x03')
                        until(ch, b'PROMPT\r\n')
                    ch.resize_pty(119, 37, 1190, 740)
                    ch.sendall(b'pending')
                    until(ch, b'pending')
                    ch.sendall(b'\x03')
                    until(ch, b'PROMPT\r\n')
                    ch.sendall(b'next\x04')
                    until(ch, b'READ=next\r\n')
                    ch.sendall(b'\x04')
                    until(ch, b'EOF\r\n')
                    assert ch.recv_exit_status() == 0 and ch.recv(1) == b''
                journal = events()
                assert journal.startswith(before) and journal.count('\nshell ') == attempt + 1
                assert 'pty xterm-256color 97 41 971 617\n' in journal
                assert 'resize 119 37 1190 740\n' in journal
                assert 'interrupt 70656e64696e67\n' in journal and 'line 6e657874\n' in journal
                assert journal.endswith('eof\n')
                if mode == 'surface':
                    assert 'cursor 1b5b343b3652\n' in journal
        print(f'{mode}: passed')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--self-test', action='store_true')
    args = parser.parse_args()
    fixture = Fixture()
    if args.self_test:
        threading.Thread(target=fixture.serve, daemon=True).start()
        self_test(fixture)
    else:
        fixture.instructions()
        with suppress(KeyboardInterrupt):
            fixture.serve()
