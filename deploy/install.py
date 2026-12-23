"""Ubuntu 22.04 installer for the verified Xiaowo host. Run as a Python zipapp."""
import base64
import fcntl
import hashlib
import io
import json
import os
from pathlib import Path
import pwd
import re
import secrets
import shutil
import subprocess
import sys
import tarfile
import time
import urllib.request
import zipfile

ROOT = Path('/opt/xiaowo')
CURRENT = ROOT / 'current'
ENV = Path('/etc/xiaowo.env')
SITE = Path('/etc/nginx/conf.d/xiaowo.conf')
MAIN = Path('/etc/nginx/nginx.conf')
UNIT = Path('/etc/systemd/system/xiaowo.service')
IP = '47.121.202.205'
NODE = ROOT / 'node'
HTTP = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def run(*args, **kwargs):
    return subprocess.run(args, check=True, **kwargs)


def write(path, content, mode=0o644):
    temp = path.with_suffix(path.suffix + '.new')
    with temp.open('wb') as f:
        os.fchmod(f.fileno(), mode)
        f.write(content.encode() if isinstance(content, str) else content)
    temp.replace(path)


def runtime():
    java = Path('/usr/lib/jvm/java-17-openjdk-amd64/bin/java')
    if not java.exists():
        os.environ.update(DEBIAN_FRONTEND='noninteractive', NEEDRESTART_MODE='l')
        install = ['apt-get', '-q', '-y', '--no-remove', '--no-install-recommends',
                   'install', 'openjdk-17-jre-headless']
        if subprocess.call(install):
            run('apt-get', 'update', '-qq')
            run(*install)
    if not java.exists():
        raise RuntimeError('Missing Java 17')
    if not NODE.exists():
        # Pin the official Linux binary package and check its npm integrity metadata.
        version = '22.23.3'
        registry = 'https://registry.npmjs.org/node-linux-x64'
        with HTTP.open(registry + '/' + version, timeout=25) as resp:
            dist = json.load(resp)['dist']
        with HTTP.open(registry + '/-/node-linux-x64-' + version + '.tgz', timeout=90) as resp:
            data = resp.read()
        digest = 'sha512-' + base64.b64encode(hashlib.sha512(data).digest()).decode()
        if digest != dist['integrity']:
            raise ValueError('Node integrity check failed')
        with tarfile.open(fileobj=io.BytesIO(data), mode='r:gz') as tf:
            write(NODE, tf.extractfile('package/bin/node').read(), 0o755)
    run(str(NODE), '--version')


def mysql(query, database=None):
    args = ['mysql', '--defaults-file=/etc/mysql/debian.cnf', '--protocol=socket',
            '--default-character-set=utf8mb4', '-NB']
    if database:
        args.append(database)
    result = subprocess.run(args, input=query.encode(), capture_output=True)
    if result.returncode:
        # MySQL error text can include SQL literals. Never log credentials.
        raise RuntimeError('MySQL ' + result.stderr.decode(errors='replace').split(':', 1)[0][:45])
    return result.stdout.decode().strip()


def database(z):
    if not ENV.exists():
        if mysql("SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name='xiaowo'") != '0':
            raise RuntimeError('Unmanaged database found')
        if mysql("SELECT COUNT(*) FROM mysql.user WHERE User='xiaowo_app'") != '0':
            raise RuntimeError('Unmanaged MySQL account found')
        password = 'Xw7!' + secrets.token_hex(24)
        mysql("CREATE DATABASE xiaowo CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci")
        write(ENV, f"""MYNOTE_DB_USER=xiaowo_app
MYNOTE_DB_PASSWORD={password}
MYNOTE_JWT_SECRET={secrets.token_hex(48)}
MYNOTE_AES_KEY={secrets.token_hex(32)}
MYNOTE_UPLOAD_DIR=/var/lib/xiaowo/upload
MYNOTE_UPLOAD_ALLOWEDIMAGE=jpg,jpeg,png,gif,webp,bmp
XIAOWO_NODE={NODE}
XIAOWO_EXT_MIGRATE=never
SPRING_DATASOURCE_URL=jdbc:mysql://127.0.0.1:3306/xiaowo?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true
SPRING_DATASOURCE_HIKARI_MINIMUMIDLE=1
SPRING_DATASOURCE_HIKARI_MAXIMUMPOOLSIZE=4
SERVER_TOMCAT_THREADS_MAX=25
SERVER_TOMCAT_THREADS_MINSPARE=2
SERVER_ADDRESS=127.0.0.1
SERVER_PORT=18081
""", 0o600)
    password = re.search(r'(?m)^MYNOTE_DB_PASSWORD=(Xw7![a-f0-9]{48})$', ENV.read_text())[1]
    mysql("CREATE USER IF NOT EXISTS 'xiaowo_app'@'127.0.0.1' IDENTIFIED BY '" + password + "'; "
          "GRANT SELECT, INSERT, UPDATE, DELETE ON xiaowo.* TO 'xiaowo_app'@'127.0.0.1'")
    if not (ROOT / 'initialized').exists():
        mysql(z.read('init.sql').decode(), 'xiaowo')
        write(ROOT / 'initialized', '1\n')
    mysql(z.read('extensions.sql').decode(), 'xiaowo')
    print('Database tables:', mysql("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='xiaowo'"))


def service():
    try:
        user = pwd.getpwnam('xiaowo')
        if user.pw_dir != '/var/lib/xiaowo' or user.pw_uid == 0:
            raise RuntimeError('Unmanaged Linux account')
    except KeyError:
        run('useradd', '--system', '--user-group', '--home-dir', '/var/lib/xiaowo',
            '--shell', '/usr/sbin/nologin', 'xiaowo')
    run('install', '-d', '-o', 'xiaowo', '-g', 'xiaowo', '-m', '750',
        '/var/lib/xiaowo', '/var/lib/xiaowo/upload')
    write(UNIT, """[Unit]
Description=Xiaowo notes
After=network.target mysql.service

[Service]
User=xiaowo
Group=xiaowo
WorkingDirectory=/var/lib/xiaowo
EnvironmentFile=/etc/xiaowo.env
ExecStart=/usr/lib/jvm/java-17-openjdk-amd64/bin/java -Xms48m -Xmx224m -Xss512k -XX:+UseSerialGC -XX:ActiveProcessorCount=2 -XX:MaxDirectMemorySize=48m -Dfile.encoding=UTF-8 -jar /opt/xiaowo/current/app.jar
Restart=on-failure
RestartSec=12
MemoryMax=600M
TasksMax=100
NoNewPrivileges=yes
PrivateTmp=yes
ProtectHome=yes
ProtectSystem=strict
ReadWritePaths=/var/lib/xiaowo
UMask=0027

[Install]
WantedBy=multi-user.target
""")
    run('systemctl', 'daemon-reload')


def activate(target):
    tmp = ROOT / 'next'
    tmp.unlink(missing_ok=True)
    tmp.symlink_to(target)
    tmp.replace(CURRENT)
    run('systemctl', 'restart', 'xiaowo')


def health(port, attempts):
    for _ in range(attempts):
        try:
            req = urllib.request.Request(f'http://127.0.0.1:{port}/api/auth/check-account?account=xwhealth',
                                         headers={'Host': IP})
            with HTTP.open(req, timeout=4) as response:
                data = json.load(response)
                if data['code'] == 200 and isinstance(data['data'], bool):
                    return
        except (OSError, ValueError, KeyError):
            pass
        time.sleep(2)
    raise RuntimeError(f'HTTP database check failed on {port}')


def nginx(z):
    site = z.read('nginx.conf').decode().replace('backend:8080', '127.0.0.1:18081')
    site = site.replace('/usr/share/nginx/html', str(CURRENT / 'web'))
    site = re.sub(r'server_name\s+_;', 'server_name ' + IP + ';', site)
    # Email + account alone is insufficient proof of ownership for public resets.
    site = site.replace('location ^~ /api/ {', '''location = /api/auth/reset-password { return 403; }
    location ^~ /api/ {''')
    write(SITE, site)
    original = MAIN.read_text()
    old = r'(?m)^([ \t]*listen\s+8080\s*;[^\n]*\n[ \t]*server_name\s+47\.121\.202\.205\s*;[^\n]*\n)(?=[ \t]*root\s+/note/note-ui/dist;)'
    changed = re.sub(old, r'\1        return 302 http://' + IP + r'$request_uri;\n', original)
    if changed != original:
        backup = ROOT / 'nginx.conf.before-xiaowo'
        if not backup.exists():
            write(backup, MAIN.read_bytes(), 0o600)
        write(MAIN, changed, MAIN.stat().st_mode & 0o777)
    run('nginx', '-t')
    run('systemctl', 'reload', 'nginx')


def deploy(z):
    run('nginx', '-t')
    previous = CURRENT.resolve() if CURRENT.is_symlink() else None
    if not previous and (SITE.exists() or UNIT.exists()):
        raise RuntimeError('Unmanaged site/service found')
    try:
        runtime()
    except (OSError, TimeoutError) as exc:
        if not Path('/usr/lib/jvm/java-17-openjdk-amd64/bin/java').exists():
            raise
        print('Node download unavailable, JS plugins disabled:', type(exc).__name__)
    database(z)
    release = ROOT / ('release-' + time.strftime('%Y%m%d-%H%M%S'))
    release.mkdir()
    for name in z.namelist():
        if name == 'app.jar' or name.startswith('web/'):
            z.extract(name, release)
    saved = {p: p.read_bytes() if p.exists() else None for p in [MAIN, SITE, UNIT]}
    try:
        service()
        activate(release)
        health(18081, 60)
        nginx(z)
        health(80, 6)
        req = urllib.request.Request('http://127.0.0.1/', headers={'Host': IP})
        if HTTP.open(req, timeout=5).read() != z.read('web/index.html'):
            raise RuntimeError('Unexpected public page')
        run('systemctl', 'enable', 'xiaowo')
        print('READY', IP, release.name)
    except Exception:
        subprocess.call(['systemctl', 'stop', 'xiaowo'])
        for p, content in saved.items():
            if content is None:
                p.unlink(missing_ok=True)
            elif not p.exists() or p.read_bytes() != content:
                write(p, content)
        run('systemctl', 'daemon-reload')
        if previous:
            activate(previous)
        else:
            CURRENT.unlink(missing_ok=True)
        run('nginx', '-t')
        run('systemctl', 'reload', 'nginx')
        raise


if __name__ == '__main__':
    os.umask(0o022)
    ROOT.mkdir(exist_ok=True)
    with (ROOT / 'deploy.lock').open('a') as lock, zipfile.ZipFile(sys.argv[0]) as archive:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        deploy(archive)
