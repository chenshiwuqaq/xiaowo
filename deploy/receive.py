"""Only command allowed to the unprivileged xwship account. Never run as root."""
import fcntl
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import time
import zipfile

BASE = Path('/opt/xiaowo/ci')
LINK = BASE / 'active'
sys.path.append(str(Path(__file__).resolve().parent))  # python3 -I, root-owned directory
from xiaowo_health import verify_release


def validate(z):
    items = z.infolist()
    names = {f.filename for f in items}
    if len(names) != len(items) or len(items) > 8000 or sum(f.file_size for f in items) > 400 << 20:
        raise ValueError('Unexpected archive size')
    if not {'app.jar', 'web/index.html'} <= names:
        raise ValueError('Missing application files')
    for n in names:
        if n != 'app.jar' and not n.startswith('web/'):
            raise ValueError('Only app.jar and web assets are accepted')
        if '\\' in n or any(s in ('', '.', '..') for s in n.split('/')):
            raise ValueError('Invalid release path')


def switch(target):
    tmp = BASE / 'next'
    tmp.unlink(missing_ok=True)
    tmp.symlink_to(target)
    tmp.replace(LINK)
    subprocess.run(['/usr/bin/sudo', '-n', '/usr/bin/systemctl', 'restart', 'xiaowo.service'],
                   check=True, timeout=95)


def activate_release(release, previous):
    try:
        switch(release)
        verify_release(release)
    except BaseException:
        if LINK.resolve() == release:
            switch(previous)
            verify_release(previous)
            print('RESTORED HTTPS', previous.name)
        raise


def receive():
    command = os.getenv('SSH_ORIGINAL_COMMAND', '')
    if command == 'check':
        print('XIAOWO_READY', LINK.resolve(strict=True).name)
        return
    match = re.fullmatch(r'publish ([0-9a-f]{40}) ([0-9a-f]{64})', command)
    if not match or os.geteuid() == 0:
        raise SystemExit('Invalid request')
    revision, digest = match.groups()
    previous = LINK.resolve(strict=True)
    with tempfile.TemporaryFile(dir=BASE) as upload:
        sha = hashlib.sha256()
        while block := sys.stdin.buffer.read(1 << 20):
            if upload.tell() + len(block) > 128 << 20:
                raise ValueError('Release too large')
            upload.write(block)
            sha.update(block)
        if digest != sha.hexdigest():
            raise ValueError('Checksum failed')
        with zipfile.ZipFile(upload) as z:
            validate(z)
            release = BASE / ('build-' + str(time.time_ns()) + '-' + revision)
            release.mkdir()
            try:
                z.extractall(release)
                with zipfile.ZipFile(release / 'app.jar') as jar:
                    jar.getinfo('BOOT-INF/classes/application.yml')
                (release / 'web/revision.txt').write_text(revision + '\n')
                activate_release(release, previous)
            except BaseException:
                if LINK.resolve() == release:
                    raise  # never delete a release that is still active
                shutil.rmtree(release)
                raise
    print('DEPLOYED', revision)
    for old in sorted(BASE.glob('build-*'), reverse=True)[3:]:
        if (re.fullmatch(r'build-\d+-[0-9a-f]{40}',old.name) and not old.is_symlink()
                and old not in (previous, release)):
            shutil.rmtree(old)


if __name__ == '__main__':
    os.umask(0o022)
    with (BASE / 'lock').open('a') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        receive()
