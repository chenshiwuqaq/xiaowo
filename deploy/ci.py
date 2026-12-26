"""Per-user Windows worker for the local Jenkins job. No Jenkins or GitHub tokens."""
from pathlib import Path
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import time
import urllib.request
import zipfile

HOME = Path(__file__).resolve().parent
REMOTE = 'https://github.com/chenshiwuqaq/xiaowo.git'
HOST = '47.121.202.205'
GIT = r'C:\Program Files\Git\cmd\git.exe'
SSH = r'C:\Windows\System32\OpenSSH\ssh.exe'


def git(*args):
    options = ['-c', 'http.sslBackend=schannel', '-c', 'credential.helper=',
               '-c', 'http.version=HTTP/1.1']
    proxy = urllib.request.getproxies().get('https', '')
    if re.fullmatch(r'https?://(?:127\.0\.0\.1|localhost):\d+', proxy):
        options += ['-c', 'http.https://github.com/.proxy=' + proxy]
    return subprocess.check_output([GIT, *options, *args], cwd=HOME, timeout=180).decode().strip()


def head():
    value = git('ls-remote', '--exit-code', REMOTE, 'refs/heads/master').split()[0]
    if not re.fullmatch('[a-f0-9]{40}', value):
        raise ValueError('Invalid remote commit')
    return value


def send(command, body=None):
    cmd = [SSH, '-F', 'none', '-T', '-i', 'release', '-o', 'IdentitiesOnly=yes',
           '-o', 'BatchMode=yes', '-o', 'StrictHostKeyChecking=yes', '-o',
           'UserKnownHostsFile=known_hosts', '-o', 'ConnectTimeout=15', '-o',
           'ServerAliveInterval=20', 'xwship@' + HOST, command]
    result = subprocess.run(cmd, cwd=HOME, stdin=body or subprocess.DEVNULL,
                            stdout=subprocess.PIPE, timeout=540)
    msg = result.stdout.decode(errors='replace').strip()
    print(msg, flush=True)
    result.check_returncode()
    return msg


def repack(source, dest):
    with zipfile.ZipFile(source) as z, zipfile.ZipFile(dest, 'w', zipfile.ZIP_DEFLATED) as output:
        for member in z.infolist():
            if member.filename == 'app.jar' or member.filename.startswith('web/'):
                output.writestr(member, z.read(member))
    return hashlib.sha256(dest.read_bytes()).hexdigest()


def check_site(revision):
    client = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    def read(path):
        with client.open('http://' + HOST + path, timeout=15) as r:
            return r.read(5000)
    if (read('/revision.txt?v=' + revision).decode().strip() != revision
            or json.loads(read('/api/auth/check-account?account=xwhealth'))['code'] != 200):
        raise RuntimeError('External validation failed')


PUSH_LOG = Path(r'E:\deskTop\xiaowo\.git\logs\refs\remotes\origin\master')

def local_push():
    lines = PUSH_LOG.read_bytes().splitlines()
    if not lines:
        return None
    line = lines[-1]
    match = re.fullmatch(rb'[0-9a-f]{40} ([0-9a-f]{40}) .+\tupdate by push', line)
    if not match:
        return None
    rev = match[1].decode('ascii')
    marker = HOME / 'last-push'
    if marker.read_text().strip() == rev:
        return None
    tmp = marker.with_suffix('.tmp')
    tmp.write_text(rev)
    tmp.replace(marker)
    return rev


def run():
    expected = local_push()
    if not expected:
        print('No new local master push')
        return
    os.environ.update(GIT_TERMINAL_PROMPT='0', GCM_INTERACTIVE='never', CI='true',
                      JAVA_HOME=r'D:\JDK17\jdk17')
    os.environ['PATH'] = (r'D:\nodejs;D:\apache-maven-3.9.8\bin;D:\JDK17\jdk17\bin;'
                          + os.environ['PATH'])
    rev = head()
    print('GitHub master', rev, flush=True)
    if rev != expected:
        print('Skipped: remote master differs from this local push')
        return
    if rev == '1cbc4fefdb322d0341a1f02c93fe3d942bdd0a07':
        raise RuntimeError('Waiting for the initial deployment commit')
    if (HOME / 'success').exists() and (HOME / 'success').read_text() == rev:
        print('No changes')
        return
    status = send('check')
    if not status.startswith('XIAOWO_READY '):
        raise RuntimeError('Release target unavailable')
    if not status.endswith('-' + rev):
        repo = HOME / 'source.git'
        if not repo.exists():
            git('init', '--bare', str(repo))
        cached = git('-C', str(repo), 'rev-parse', '--verify', 'HEAD') if (repo / 'refs/heads/master').exists() else ''
        if cached != rev:
            git('-C', str(repo), 'fetch', '--no-tags', '--depth=1', REMOTE, 'refs/heads/master')
            if git('-C', str(repo), 'rev-parse', 'FETCH_HEAD') != rev:
                raise RuntimeError('Remote changed, waiting for another local push')
        archive = HOME / 'tree.zip'
        git('-C', str(repo), 'archive', '--format=zip', '--output=' + str(archive),
            rev, 'MyNote', 'Mynote_UI', 'deploy')
        work = HOME / 'work'
        if work.exists():
            if work.is_symlink() or work.resolve().parent != HOME:
                raise RuntimeError('Unexpected workspace')
            shutil.rmtree(work)
        with zipfile.ZipFile(archive) as z:
            z.extractall(work)
        subprocess.run([sys.executable, '-X', 'utf8', 'deploy/build.py'],
                       cwd=work, stdout=sys.stdout, stderr=subprocess.STDOUT, timeout=900, check=True)
        release = HOME / 'publish.zip'
        digest = repack(work / 'out/xiaowo.zip', release)
        if head() != rev:
            raise RuntimeError('Newer commit detected, skipping stale release')
        with release.open('rb') as body:
            if 'DEPLOYED ' + rev not in send('publish ' + rev + ' ' + digest, body):
                raise RuntimeError('Deployment unconfirmed')
    check_site(rev)
    (HOME / 'success').write_text(rev)
    print('VERIFIED', rev, flush=True)


if __name__ == '__main__':
    # Scheduled tasks launch pythonw. Give all build tools one invisible console.
    if Path(sys.executable).name.lower() == 'pythonw.exe':
        with (HOME / 'launcher.log').open('w', encoding='utf8') as log:
            sys.exit(subprocess.call(
                [str(Path(sys.executable).with_name('python.exe')), '-I', '-X', 'utf8',
                 str(Path(__file__).resolve()), *sys.argv[1:]],
                cwd=HOME, stdin=subprocess.DEVNULL, stdout=log, stderr=subprocess.STDOUT,
                creationflags=subprocess.CREATE_NO_WINDOW))
    if sys.argv[1:] in (['--check'], ['--check-ssh']):
        if not send('check').startswith('XIAOWO_READY '):
            sys.exit(1)
        if sys.argv[1] == '--check':
            print(head())
    else:
        import traceback
        with (HOME / 'last.log').open('w', encoding='utf8') as log:
            sys.stdout = sys.stderr = log
            print(time.strftime('%Y-%m-%d %H:%M:%S'), flush=True)
            try:
                run()
            except Exception:
                traceback.print_exc()
                sys.exit(1)
