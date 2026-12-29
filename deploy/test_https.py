"""Loopback rehearsal with an official nginx/Windows zip and a disposable IP certificate."""
import http.client
import io
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import socket
import ssl
import subprocess
import sys
import tempfile
import shutil
from contextlib import ExitStack
import threading
from unittest.mock import patch
import zipfile

import xiaowo_health as health

if sys.platform == 'win32':
    # Stub Linux-only imports. The Nginx binary and HTTPS connections are real.
    with patch.dict(sys.modules, {'pwd': object(), 'fcntl': object()}):
        import install, receive
else:
    import install, receive

ROOT = Path(__file__).resolve().parents[1]


class Api(BaseHTTPRequestHandler):
    def do_GET(self):
        valid = (self.path == health.CHECK
                 and self.headers.get('Origin') == 'https://' + health.HOST
                 and self.headers.get('X-Forwarded-Proto') == 'https'
                 and self.headers.get('Host') == health.HOST)
        self.send_response(200 if valid else 403)
        self.end_headers()
        self.wfile.write(b'{"code":200,"data":true}')

    def log_message(self, *args):
        pass


def port():
    with socket.socket() as s:
        s.bind(('127.0.0.1', 0))
        return s.getsockname()[1]


def rehearse(root, api):
    with zipfile.ZipFile(sys.argv[1]) as archive:
        name, = [n for n in archive.namelist() if n.endswith('/nginx.exe')]
        exe = Path(archive.extract(name, root))
    base = exe.parent
    for subdir in ['logs', 'temp', 'web']:
        (base / subdir).mkdir()
    subprocess.run([sys.argv[2], 'req', '-x509', '-nodes', '-newkey', 'rsa:2048', '-days', '1',
                    '-subj', '/CN=localhost', '-addext', 'subjectAltName=IP:' + health.HOST,
                    '-keyout', 'privkey.pem', '-out', 'fullchain.pem'], cwd=base,
                   check=True, stderr=subprocess.PIPE)
    plain, tls = port(), port()
    with zipfile.ZipFile(io.BytesIO(), 'w') as bundle:
        bundle.write(ROOT / 'Mynote_UI/nginx.conf', 'nginx.conf')
        bundle.write(ROOT / 'deploy/https.conf', 'https.conf')
        site = install.site_config(bundle)
    site = (site.replace('listen 80;', f'listen 127.0.0.1:{plain};')
            .replace('listen 443 ', f'listen 127.0.0.1:{tls} ')
            .replace('/opt/xiaowo/current/web', 'web')
            .replace('/etc/xiaowo-acme/live/' + health.HOST + '/', '')
            .replace('127.0.0.1:18081', '127.0.0.1:' + str(api.server_port))
            .replace(r'~^http:127\.0\.0\.1:', r'~^http:127\.0\.0\.2:'))
    (base / 'site.conf').write_text(site)
    (base / 'nginx.conf').write_text('events {}\nhttp { include site.conf; }')
    command = [exe, '-c', 'nginx.conf']
    flags = dict(cwd=base, creationflags=subprocess.CREATE_NO_WINDOW)
    subprocess.run(command + ['-t'], check=True, **flags)
    server = subprocess.Popen(command, **flags)
    real_http, real_https = http.client.HTTPConnection, http.client.HTTPSConnection
    trust = ssl.create_default_context(cafile=str(base / 'fullchain.pem'))

    def loopback(host, **kw):
        conn = real_https(host, tls, timeout=5, context=trust)
        conn._create_connection = lambda addr, *a: socket.create_connection(('127.0.0.1', tls), *a)
        return conn

    def fixture(letter):
        target = base / letter
        (target / 'web').mkdir(parents=True)
        (target / 'web/index.html').write_text(f'<html>{letter}</html>')
        (target / 'web/revision.txt').write_text(letter * 40)
        return target

    old, new, bad = [fixture(key) for key in 'abc']
    active = old
    seen = []

    def switch(target):
        nonlocal active
        active = target
        shutil.copytree(target / 'web', base / 'web', dirs_exist_ok=True)
        if target == bad:
            (base / 'web/revision.txt').write_text('d' * 40)

    def verify(target, **kwargs):
        health.verify_release(target, attempts=1)
        health.verify(revision=target.name * 40, index=(target / 'web/index.html').read_bytes())
        assert health.request('/api/auth/reset-password')[0] == 403
        seen.append(target.name)

    def test_flow(label, deploy):
        seen.clear()
        switch(old)
        health.verify_release(old, attempts=3)
        deploy(new, old)
        assert active == new
        try:
            deploy(bad, new)
        except RuntimeError as exc:
            if 'revision' not in str(exc):
                raise
        else:
            raise AssertionError('Mismatch undetected')
        assert active == new and seen == ['b', 'b']
        print(label, 'new release and automatic rollback passed HTTPS/redirect/ACME/API/revision checks')

    try:
        # Keep TLS and HTTP real. Substitute Windows file copies for Linux symlinks and systemd.
        with ExitStack() as stack:
            stack.enter_context(patch.object(health, 'HTTPSConnection', loopback))
            stack.enter_context(patch.object(health, 'HTTPConnection',
                                             lambda *a, **k: real_http('127.0.0.1', plain, timeout=5)))
            stack.enter_context(patch.multiple(receive, switch=switch, verify_release=verify))
            link = stack.enter_context(patch.object(receive, 'LINK'))
            link.resolve.side_effect = lambda: active
            test_flow('Jenkins receiver', receive.activate_release)
            # Exercise the installer's actual config write, reload and snapshot restore.
            config = base / 'site.conf'
            main = base / 'main'
            main.write_text('events {}')

            def run(*args):
                if args == ('nginx', '-t'):
                    subprocess.run(command + ['-t'], check=True, **flags)
                elif args == ('systemctl', 'reload', 'nginx'):
                    subprocess.run(command + ['-s', 'reload'], check=True, **flags)

            stack.enter_context(patch.object(install, 'run', run))
            stack.enter_context(patch.object(install.os, 'fchmod', create=True))
            stack.enter_context(patch.object(install, 'site_config',
                                             lambda z: site + '# release ' + active.name + '\n'))
            for name in ('service', 'health'):
                stack.enter_context(patch.object(install, name))
            stack.enter_context(patch.object(install.subprocess, 'call'))
            stack.enter_context(patch.multiple(install, activate=switch, verify_release=verify,
                                               MAIN=base / 'main', SITE=base / 'site.conf', UNIT=base / 'unit'))
            test_flow('Installer', lambda target, previous: install.switch_release(None, target, previous))
            assert config.read_bytes() == (site + '# release b\n').encode()
            verify(new)
    finally:
        if server.poll() is None:
            subprocess.run(command + ['-s', 'quit'], check=True, **flags)
            server.wait(timeout=15)


if __name__ == '__main__':
    with tempfile.TemporaryDirectory(dir=ROOT / 'out') as folder, ThreadingHTTPServer(('127.0.0.1', 0), Api) as api:
        threading.Thread(target=api.serve_forever, daemon=True).start()
        try:
            rehearse(Path(folder), api)
        finally:
            api.shutdown()
