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
            def execute(data):
                result = sql(data)
                if result.returncode:
                    raise RuntimeError(result.stderr.decode(errors="replace"))
                return result.stdout.strip()

            execute((ROOT / "sql/01_schema.sql").read_bytes())
            execute(b"""USE newnote;
                INSERT INTO mn_user(account,username,password,email) VALUES
                ('legacy_case','fixture','unusable','legacy@example.invalid');
                INSERT INTO mn_note(user_id,title,content) VALUES(999,'before','draft');
            """)
            # Exercise a logical backup and a separate restore before changing the disposable original.
            dump = subprocess.run([BIN / "mysqldump.exe", "--no-defaults", *host, "--single-transaction",
                                   "--hex-blob", "--set-gtid-purged=OFF", "--skip-add-drop-table", "newnote"],
                                  env=env, check=True, stdout=subprocess.PIPE).stdout
            execute(b"CREATE DATABASE rehearsal CHARACTER SET utf8mb4; USE rehearsal;\n" + dump)
            fingerprint = b"""SELECT COUNT(*),SUM(CRC32(CONCAT(id,title,content,update_time))) FROM mn_note;
                SELECT COUNT(*),SUM(CRC32(CONCAT(id,account,username,password))) FROM mn_user;"""
            before = execute(b"USE newnote;" + fingerprint)
            assert before == execute(b"USE rehearsal;" + fingerprint)
            for db in (b"rehearsal", b"newnote"):
                prefix = b"USE " + db + b";\n"
                for name in ("12_windows_sync.sql", "13_recovery.sql"):
                    execute(prefix + (ROOT / "sql" / name).read_bytes())
                assert before == execute(prefix + fingerprint)
                assert execute(prefix + b"""SELECT COUNT(*) FROM mn_note WHERE content='draft'
                    AND revision=1 AND length(note_uid)=36;
                    SELECT COUNT(*) FROM mn_user WHERE account='legacy_case' AND session_version=0
                    AND recovery_hash IS NULL AND recovery_question IS NULL;""").splitlines() == [b"1", b"1"]
            print("Backup restore and incremental migrations verified", flush=True)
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
