"""Build from the checked-out tree without copying development credentials."""
import argparse
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from zipfile import ZipFile, ZIP_DEFLATED, ZIP_STORED

ROOT = Path(__file__).resolve().parents[1]
API = ROOT / 'MyNote'
UI = ROOT / 'Mynote_UI'
OUT = ROOT / 'out'
PLUGIN_SQL = ('10_extensions.sql', '11_plugin_composition.sql', '14_plugin_platform.sql')


def run(cwd, exe, *args):
    if os.name == 'nt' and exe in ('mvn', 'npm'):
        exe += '.cmd'
    subprocess.run([shutil.which(exe) or exe, *args], cwd=cwd, check=True)


def backend(offline):
    with tempfile.TemporaryDirectory(dir=OUT) as tmp:
        stage = Path(tmp) / API.name
        stage.mkdir()
        # CompositionTest reads the shipped examples relative to the backend.
        shutil.copytree(UI / 'src/plugins', Path(tmp) / UI.name / 'src/plugins')
        shutil.copy(API / 'pom.xml', stage)
        for folder in ['src', 'runtime/examples']:
            shutil.copytree(API / folder, stage / folder)
        (stage / 'sql').mkdir()
        for name in PLUGIN_SQL:
            shutil.copy(API / 'sql' / name, stage / 'sql')
        conf = stage / 'src/main/resources/application.yml'
        yml = conf.read_text(encoding='utf-8')
        for field, value in {
            'password': '${MYNOTE_DB_PASSWORD}', 'secret': '${MYNOTE_JWT_SECRET}',
            'aes-key': '${MYNOTE_AES_KEY}', 'trust-all-certificates': 'false',
            'org.example.mynote': 'info',
        }.items():
            yml, count = re.subn(r'(?m)^([ ]*' + re.escape(field) + r': ).*$',
                                 lambda m: m[1] + value, yml)
            if count != 1:
                raise ValueError(f'Check application.yml field {field}')
        conf.write_text(yml, encoding='utf-8')
        run(stage, 'mvn', *(['-o'] if offline else []), '-B', '-q', 'package',
            '-Dtest=!*MyNoteApplicationTests')
        jar, = (stage / 'target').glob('*.jar')
        shutil.copy(jar, OUT / 'app.jar')


def frontend(offline):
    if not offline:
        run(UI, 'npm', 'ci', '--prefer-offline', '--no-audit', '--no-fund')
    run(UI, 'npm', 'run', 'type-check')
    run(UI, 'npm', 'run', 'build-only', '--', '--outDir', str(OUT / 'web'), '--emptyOutDir')


def schema():
    parts = []
    for name in ['01_schema','08_market','10_extensions','03_seed_knowledge','04_seed_reference']:
        sql = (API / f'sql/{name}.sql').read_text(encoding='utf-8-sig')
        sql = re.sub(r'(?im)^(?:--.*|(?:CREATE DATABASE|USE|DROP TABLE|TRUNCATE TABLE) [^;]+;)\s*$', '', sql)
        if re.search(r'(?im)^\s*(DROP|TRUNCATE|DELETE|UPDATE|USE|CREATE DATABASE)\b', sql):
            raise ValueError(name)
        sql = re.sub(r'(?m)^CREATE TABLE (?!IF NOT EXISTS)', 'CREATE TABLE IF NOT EXISTS ', sql)
        parts.append(sql)
    return '\n'.join(parts)


def package():
    web = OUT / 'web'
    # Jenkins exports only app.jar and web/. Keep the signed Windows channel across web-only releases.
    if os.name == 'nt':
        cache = Path.home() / 'AppData/Local/XiaowoCI/windows'
        if cache.is_dir() or (os.environ.get('CI') == 'true' and ROOT.parent == cache.parent):
            run(ROOT, 'powershell.exe', '-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'RemoteSigned', '-File',
                str(ROOT / 'deploy/windows-release.ps1'), '-Cache', str(cache))
    shutil.copytree(UI / 'node_modules/vditor/dist', web / 'vditor/dist', dirs_exist_ok=True)
    if not (web / 'index.html').is_file() or not (web / 'vditor/dist/index.min.js').is_file():
        raise RuntimeError('Incomplete site')
    bundle = OUT / 'xiaowo.zip'
    with ZipFile(bundle, 'w', ZIP_DEFLATED) as z:
        z.write(ROOT / 'deploy/install.py', '__main__.py')
        for module in ('xiaowo_health.py', 'https.conf'):
            z.write(ROOT / 'deploy' / module, module)
        z.write(OUT / 'app.jar', 'app.jar', ZIP_STORED)
        z.write(UI / 'nginx.conf', 'nginx.conf')
        z.writestr('init.sql', schema())
        for script in ('12_windows_sync.sql', '13_recovery.sql'):
            z.write(API / 'sql' / script, script)
        z.writestr('extensions.sql', '\n'.join(
            (API / 'sql' / name).read_text(encoding='utf-8-sig') for name in PLUGIN_SQL))
        for p in web.rglob('*'):
            if p.is_file() and p.suffix != '.map':
                z.write(p, p.relative_to(OUT))
    print(hashlib.sha256(bundle.read_bytes()).hexdigest(), bundle)


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--offline', action='store_true')
    parser.add_argument('--only', choices=['backend', 'package'])
    args = parser.parse_args()
    OUT.mkdir(exist_ok=True)
    if not args.only:
        frontend(args.offline)
    if args.only != 'package':
        backend(args.offline)
    if args.only != 'backend':
        package()
