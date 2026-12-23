"""Optional trusted-operator deployment via an existing OpenSSH configuration."""
import argparse
import hashlib
from pathlib import Path
import subprocess
import sys
import urllib.request
import zipfile

from build import OUT, ROOT

HOST = '47.121.202.205'


def main():
    cli = argparse.ArgumentParser()
    cli.add_argument('--offline', action='store_true')
    cli.add_argument('--built', action='store_true', help='use the existing out/xiaowo.zip')
    cli.add_argument('--check', action='store_true', help='only validate the existing bundle')
    args = cli.parse_args()
    if not args.built and not args.check:
        subprocess.run([sys.executable, str(ROOT / 'deploy/build.py')]
                       + (['--offline'] if args.offline else []), check=True)
    path = OUT / 'xiaowo.zip'
    with zipfile.ZipFile(path) as bundle:
        if bundle.testzip() or not {'app.jar', 'web/index.html', '__main__.py',
                                   'extensions.sql', 'init.sql'}.issubset(bundle.namelist()):
            raise ValueError('Invalid bundle')
        index = bundle.read('web/index.html')
    digest = hashlib.sha256(path.read_bytes()).hexdigest()
    print('SHA256', digest, flush=True)
    if args.check:
        return

    # Only an already-authorized server administrator can deploy a zipapp as root.
    # Never prompt for a key, password or host trust from a CI worker.
    command = f"""set -eu
test "$(id -u)" = 0
umask 077
file=$(mktemp /root/xiaowo.XXXXXXXX)
trap 'rm -f "$file"' EXIT
cat > "$file"
echo "{digest}  $file" | sha256sum -c -
python3 -u "$file"
"""
    with path.open('rb') as body:
        subprocess.run(['ssh', '-T', '-o', 'BatchMode=yes', '-o', 'StrictHostKeyChecking=yes',
                        '-o', 'ConnectTimeout=12', 'root@' + HOST, command],
                       stdin=body, check=True, timeout=900)
    with urllib.request.urlopen('http://' + HOST + '/', timeout=15) as response:
        if response.read() != index:
            raise RuntimeError('External homepage differs from the verified bundle')
    print('Verified http://' + HOST + '/')


if __name__ == '__main__':
    main()
