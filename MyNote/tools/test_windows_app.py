"""Run the Windows WebView, Spring, MySQL and an installed Ollama model on loopback only."""
import json
import os
import secrets
import shutil
import socket
import ssl
import subprocess
import sys
import time
import urllib.request
from contextlib import ExitStack, contextmanager
from pathlib import Path

from test_windows_sync import ROOT, run


def port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


@contextmanager
def service(args, env, root, log):
    with (root / log).open("wb") as out:
        proc = subprocess.Popen(args, cwd=root, env=env, stdout=out, stderr=subprocess.STDOUT,
                                creationflags=subprocess.CREATE_NO_WINDOW)
        try:
            yield proc
        finally:
            if log == "ollama.log" and proc.poll() is None:
                try:
                    # Release the child runner before closing its inherited log on Windows.
                    unload = urllib.request.Request("http://" + env["OLLAMA_HOST"] + "/api/generate",
                        json.dumps({"model":"qwen:4b","keep_alive":0}).encode(), {"Content-Type":"application/json"})
                    with urllib.request.urlopen(unload, timeout=15) as response:
                        response.read()
                    time.sleep(2)
                except OSError:
                    pass
            if proc.poll() is None:
                proc.terminate()
                proc.wait(timeout=20)


def wait(proc, url, context=None):
    for _ in range(300):
        if proc.poll() is not None:
            raise RuntimeError("Service startup failed")
        try:
            with urllib.request.urlopen(url, context=context, timeout=3) as res:
                return json.load(res)
        except OSError:
            time.sleep(.35)
    raise TimeoutError("Local service unavailable")


def verify(root, settings, sql):
    web = "--web-only" in sys.argv
    if not web and not os.environ.get("OLLAMA_MODELS"):
        raise RuntimeError("Set OLLAMA_MODELS to an existing local model directory")
    # Give only the temporary accounts the server-side sync permission.
    result = sql(b"""USE newnote;
        CREATE TRIGGER windows_fixture AFTER INSERT ON mn_user FOR EACH ROW
        INSERT INTO mn_sync_state(user_id,seq,floor_seq,strict_mode) VALUES(NEW.id,0,0,1);
    """)
    assert result.returncode == 0
    model_port, api_port = port(), port()
    model = "qwen:4b"
    env = dict(os.environ, OLLAMA_HOST=f"127.0.0.1:{model_port}", OLLAMA_NO_CLOUD="1",
               OLLAMA_NUM_PARALLEL="1", OLLAMA_KEEP_ALIVE="3m", OLLAMA_CONTEXT_LENGTH="4096")
    jar = shutil.copyfile(next((ROOT / "target").glob("MyNote-*.jar")), root / "app.jar")
    java = Path(env["JAVA_HOME"]) / "bin"
    keytool = java / "keytool.exe"
    store = root / "test.p12"
    cert = root / "test.der"
    pw = secrets.token_hex(16)
    args = [keytool, "-keystore", store, "-storepass", pw, "-alias", "test"]
    subprocess.run([*args, "-genkeypair", "-keyalg", "RSA", "-dname", "CN=localhost", "-validity", "1",
                    "-ext", "SAN=IP:127.0.0.1", "-storetype", "PKCS12"], check=True)
    subprocess.run([*args, "-exportcert", "-file", cert], check=True)
    context = ssl.create_default_context(cadata=cert.read_bytes())
    backend = dict(env, SERVER_ADDRESS="127.0.0.1", SERVER_PORT=str(api_port), SERVER_SSL_ENABLED="true",
                   SERVER_SSL_KEY_STORE=store.as_uri(), SERVER_SSL_KEY_STORE_PASSWORD=pw,
                   SPRING_DATASOURCE_URL=settings["XW_TEST_URL"]+"&allowPublicKeyRetrieval=true&characterEncoding=utf8",
                   MYNOTE_DB_PASSWORD=settings["XW_TEST_PASSWORD"], MYNOTE_DB_USER="root",
                   MYNOTE_JWT_SECRET=secrets.token_hex(32), MYNOTE_AES_KEY=secrets.token_hex(16),
                   MYNOTE_UPLOAD_DIR=str(root / "uploads"), MYNOTE_SCHOLAR_ENABLED="false",
                   MYNOTE_WEATHER_GEOCODINGURL="http://127.0.0.1:1/", MYNOTE_WEATHER_FORECASTURL="http://127.0.0.1:1/",
                   LOGGING_LEVEL_ORG_EXAMPLE_MYNOTE="INFO")
    with ExitStack() as stack:
        spring = stack.enter_context(service([java / "java.exe", "-Xmx512m", "-jar", jar], backend, root, "api.log"))
        if not web:
            llm = stack.enter_context(service([shutil.which("ollama"), "serve"], env, root, "ollama.log"))
            url = "http://" + env["OLLAMA_HOST"]
            catalog = wait(llm, url + "/api/tags")
            assert model in [m["name"] for m in catalog["models"]], "Local Qwen model missing"
            request = urllib.request.Request(url + "/api/generate", json.dumps({"model":model,"prompt":"只回复好",
                "stream":False,"options":{"num_predict":4}}).encode(), {"Content-Type":"application/json"})
            with urllib.request.urlopen(request, timeout=120) as response:
                assert json.load(response)["response"].strip()
            print("Local Qwen inference OK", flush=True)
        try:
            data = wait(spring, f"https://127.0.0.1:{api_port}/api/auth/providers", context)
            assert data["code"] == 200
        except Exception:
            for line in (root/"api.log").read_text(errors="ignore").splitlines():
                if "Caused by:" in line:
                    print(line.split(":")[:2])
            raise
        print("Spring HTTPS ready", flush=True)
        if web:
            subprocess.run(["node", "Mynote_UI/desktop/web-recovery.mjs", str(api_port), cert, root / "web"],
                           cwd=ROOT.parent, check=True)
            time.sleep(2)
            return
        client = dict(os.environ, XW_LOCAL_PORT=str(api_port), XW_LOCAL_CERT=str(cert), XW_MODEL_PORT=str(model_port))
        while True:
            result = subprocess.run(["cargo", "test", "--manifest-path", "Mynote_UI/src-tauri/Cargo.toml",
                       "--release", "--offline", "--locked", "account_model_window", "--", "--ignored",
                       "--nocapture", "--test-threads=1"], cwd=ROOT.parent, env=client,
                       stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
            print(result.stdout.decode("utf8",errors="replace"), flush=True)
            for line in (root/"api.log").read_text(errors="ignore").splitlines()[-120:]:
                if "Caused by:" in line or "ERROR " in line:
                    print(line[:145])
            if result.returncode == 0:
                counts = sql(b"""USE newnote;
                    SELECT (SELECT COUNT(*) FROM mn_user), (SELECT COUNT(*) FROM mn_ai_config),
                           (SELECT COUNT(*) FROM mn_ai_message), (SELECT COUNT(*) FROM mn_note);
                """)
                assert counts.returncode == 0
                # Two user turns and two model replies must belong to the same persisted session.
                history = sql(b"""USE newnote;
                    SELECT COUNT(*) FROM (
                        SELECT session_id FROM mn_ai_message WHERE user_id=(SELECT MAX(id) FROM mn_user)
                        GROUP BY session_id HAVING SUM(role='assistant')>=2 AND SUM(role='user')>=2
                    ) t;
                """)
                assert history.returncode == 0 and int(history.stdout.strip()) >= 1
                persisted = sql("""USE newnote;
                    SELECT COUNT(*) FROM mn_user u JOIN mn_note n ON n.user_id=u.id
                    WHERE u.id=(SELECT MAX(id) FROM mn_user) AND u.theme_mode='dark'
                      AND u.intro='窗边的薄荷' AND n.title='春天的早晨'
                      AND CHAR_LENGTH(TRIM(SUBSTRING_INDEX(n.content, '长出了新叶，', -1))) > 0
                      AND n.content LIKE '%长出了新叶，%';
                """.encode())
                assert persisted.returncode == 0 and persisted.stdout.strip() == b"1", "Note or profile not synced"
                print("Isolated users, configs, messages, notes:", counts.stdout.decode().strip())
                return
            if "--retry" not in sys.argv or input("Retry with a new account? [y/N]").strip() != "y":
                result.check_returncode()


if __name__ == "__main__":
    run(verify)
