"""Read-only release checks. Direct TLS, no proxy, redirects or exceptions to trust."""
from http.client import HTTPConnection, HTTPSConnection, HTTPException
import json
from pathlib import Path
import re
import socket
import ssl
import time

HOST = '47.121.202.205'
CHECK = '/api/auth/check-account?account=xwhealth'
CHALLENGE = '/.well-known/acme-challenge/xiaowo-verification-missing'


def request(path, *, local=False, secure=True):
    if secure:
        # Verify the public IP SAN even when the server cannot hairpin its own public IP.
        conn = HTTPSConnection(HOST, timeout=10, context=ssl.create_default_context())
        if local:
            conn._create_connection = lambda addr, *a, **kw: socket.create_connection(
                ('127.0.0.1', addr[1]), *a, **kw)
    else:
        conn = HTTPConnection('127.0.0.1' if local else HOST, timeout=10)
    try:
        headers = {'Host': HOST}
        if secure and path == CHECK:
            # Exercise the same Origin check as a browser POST without writing data.
            headers['Origin'] = 'https://' + HOST
        conn.request('GET', path, headers=headers)
        response = conn.getresponse()
        return response.status, response.getheader('Location'), response.read(2 << 20)
    finally:
        conn.close()


def verify(*, revision=None, index=None, local=False):
    def fetch(path):
        status, _, content = request(path, local=local)
        if status != 200:
            raise RuntimeError(f'HTTPS {path} returned {status}')
        return content

    page = fetch('/')
    if b'<html' not in page.lower() or (index is not None and page != index):
        raise RuntimeError('Unexpected HTTPS homepage')
    if revision is not None:
        if not re.fullmatch('[0-9a-f]{40}', revision) or fetch('/revision.txt').strip() != revision.encode():
            raise RuntimeError('Unexpected HTTPS revision')
    data = json.loads(fetch(CHECK))
    if not isinstance(data, dict) or data.get('code') != 200 or not isinstance(data.get('data'), bool):
        raise RuntimeError('HTTPS database check failed')
    if not local:
        path = '/revision.txt?verify=1'
        if request(path, secure=False)[:2] != (308, 'https://' + HOST + path):
            raise RuntimeError('Expected exact HTTP to HTTPS redirect')
        if request(CHALLENGE, secure=False)[0] != 404:
            raise RuntimeError('ACME challenge path unavailable')
    return True


def verify_release(target, attempts=60):
    web = Path(target) / 'web'
    marker = web / 'revision.txt'
    revision = marker.read_text().strip() if marker.exists() else None
    index = (web / 'index.html').read_bytes()
    for attempt in range(attempts):
        try:
            return verify(local=True, revision=revision, index=index)
        except (OSError, ValueError, HTTPException, RuntimeError):
            if attempt + 1 == attempts:
                raise
            time.sleep(2)


if __name__ == '__main__':
    import sys
    verify(revision=sys.argv[1])
    print('HTTPS OK', sys.argv[1])
