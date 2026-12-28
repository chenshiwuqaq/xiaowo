"""Isolated MySQL 5.7 rehearsal. Uses no developer database or existing credentials."""
import os
from pathlib import Path
import secrets
import shutil
import socket
import subprocess
import tempfile
import time

ROOT = Path(__file__).resolve().parents[1]
BIN = Path(shutil.which("mysqld.exe")).resolve().parent


def run(verify=None):
    with tempfile.TemporaryDirectory(prefix="mysql-", dir=ROOT.parent / "out") as tmp:
        root = Path(tmp)
        common = [BIN / "mysqld.exe", "--no-defaults", f"--basedir={BIN.parent}",
                  f"--datadir={root / 'data'}", f"--log-error={root / 'mysql.log'}",
                  "--innodb-buffer-pool-size=32M", "--innodb-log-file-size=5M"]
        subprocess.run([*common, "--initialize-insecure"], check=True)
        password = secrets.token_hex(24)
        init = root / "init.sql"
        init.write_text(f"ALTER USER 'root'@'localhost' IDENTIFIED BY '{password}';\n", encoding="ascii")
        with socket.socket() as s:
            s.bind(("127.0.0.1", 0))
            port = s.getsockname()[1]
        host = ["--protocol=tcp", "-h127.0.0.1", f"-P{port}", "-uroot"]
        env = dict(os.environ, MYSQL_PWD=password)
        server = subprocess.Popen([*common, "--bind-address=127.0.0.1", f"--port={port}", f"--init-file={init}"])
        try:
            def sql(data):
                return subprocess.run([BIN / "mysql.exe", "--no-defaults", *host, "-NB", "--default-character-set=utf8mb4"],
                                      input=data, stdout=subprocess.PIPE, stderr=subprocess.PIPE, env=env)
            for _ in range(100):
                if server.poll() is not None:
                    raise RuntimeError("test database failed to start")
                if sql(b"SELECT 1").returncode == 0:
                    break
                time.sleep(.2)
            else:
                raise RuntimeError("test database not ready")
            # Only the freshly initialized disposable server receives the legacy schema.
            for data in [(ROOT / "sql/01_schema.sql").read_bytes(),
                         b"USE newnote; INSERT INTO mn_note(user_id,title,content) VALUES(999,'before','draft');",
                         b"USE newnote;\n" + (ROOT / "sql/12_windows_sync.sql").read_bytes()]:
                result = sql(data)
                if result.returncode:
                    raise RuntimeError(result.stderr.decode(errors="replace"))
            result = sql(b"USE newnote; SELECT COUNT(*) FROM mn_note WHERE content='draft' AND revision=1 AND length(note_uid)=36;")
            assert result.stdout.strip() == b"1"
            print("Incremental migration verified", flush=True)
            settings = dict(os.environ, XW_TEST_USER="root", XW_TEST_PASSWORD=password,
                            XW_TEST_URL=f"jdbc:mysql://127.0.0.1:{port}/newnote?useSSL=false&serverTimezone=Asia/Shanghai",
                            XW_TEST_DRIVER="com.mysql.cj.jdbc.Driver",
                            XW_TEST_DIALECT="org.hibernate.dialect.MySQLDialect", XW_TEST_SCHEMA="none")
            if verify is not None:
                return verify(root, settings, sql)
            subprocess.run([shutil.which("mvn.cmd"), "-o", "-Dtest=SyncIntegrationTest", "test"],
                           env=settings, cwd=ROOT, check=True)
        finally:
            if server.poll() is None:
                subprocess.run([BIN / "mysqladmin.exe", "--no-defaults", *host, "shutdown"], env=env, timeout=30)
                server.wait(timeout=30)


if __name__ == "__main__":
    run()
