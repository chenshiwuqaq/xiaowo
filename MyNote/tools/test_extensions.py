"""Integration check for disposable local instances; creates fixture accounts and plugin releases."""
import io
import json
import sys
import threading
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.request import build_opener, ProxyHandler, Request
from zipfile import ZipFile

BASE = "http://127.0.0.1:19765/api"
MCP = "http://127.0.0.1:8765/mcp"
NETWORK = "http://127.0.0.1:8765/count"
opener = build_opener(ProxyHandler({}))


def api(token, path, body=None, method=None, reject=False):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    if isinstance(body, bytes):
        boundary = uuid.uuid4().hex
        headers["Content-Type"] = "multipart/form-data; boundary=" + boundary
        data = (f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="test.zip"\r\nContent-Type: application/zip\r\n\r\n'.encode()
                + body + f'\r\n--{boundary}--\r\n'.encode())
    else:
        data = json.dumps(body).encode() if body is not None else None
    with opener.open(Request(BASE + path, data, headers, method=method), timeout=35) as response:
        if response.headers.get_content_type() == "application/zip":
            return response.read()
        result = json.load(response)
    assert (result["code"] == 200) != reject, (path, result["code"], result.get("message"))
    return result.get("data")


def account():
    name = "test_" + uuid.uuid4().hex[:10]
    return api(None, "/auth/register", dict(account=name, username=name, password=uuid.uuid4().hex,
                                              question="My recovery phrase?", answer=uuid.uuid4().hex, email=name + "@example.com"))["token"]


def bundle(manifest, code):
    buf = io.BytesIO()
    with ZipFile(buf, "w") as archive:
        archive.writestr("manifest.json", json.dumps(manifest))
        archive.writestr("index.js", code)
    return buf.getvalue()


class Model(BaseHTTPRequestHandler):
    def do_POST(self):
        data = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        last = data["messages"][-1]
        msg = dict(role="assistant")
        if last["role"] == "tool":
            assert last["tool_call_id"] == "demo-call" and "2" in last["content"]
            msg["content"] = "tool result received"
        else:
            fn = data["tools"][0]["function"]
            args = {"term": "ab"}
            if "text" in fn["parameters"]["properties"]:
                args["text"] = "abab"
            msg["tool_calls"] = [dict(type="function", id="demo-call", function=dict(
                name=fn["name"], arguments=json.dumps(args)))]
        self.send_response(200)
        self.end_headers()
        self.wfile.write(json.dumps({"choices": [{"message": msg}]}).encode())


def main():
    author, user = account(), account()
    note = api(user, "/note", dict(title="Sample", content="ab ab\nhello", noteType=4))["id"]
    prefix = "/extensions"
    sample = Path("runtime/examples/word-count.zip").read_bytes()
    api(author, prefix + "/upload", sample)
    api(author, prefix + "/upload", sample, reject=True)
    releases = api(author, prefix)
    draft = next(r for r in releases if r["mine"])
    assert not any(r["id"] == draft["id"] for r in api(user, prefix))

    def publish_install(item):
        route = prefix + "/" + str(item["id"])
        api(user, route + "/publish", {"published": True}, "PUT", reject=True)
        api(author, route + "/publish", {"published": True}, "PUT")
        api(user, route + "/install", {"permissions": ["invalid"]}, "PUT", reject=True)
        api(user, route + "/install", {"permissions": item["manifest"]["permissions"]}, "PUT")
        return "ext:" + str(item["id"]) + ":" + item["manifest"]["tools"][0]["name"]

    def run(tool, args, confirm=None, reject=False):
        params = dict(args=args)
        if confirm:
            params["confirmation"] = confirm
        return api(user, "/ai/tools/run", dict(id=tool, noteId=note, params=params), reject=reject)

    local = publish_install(draft)
    assert any(t["id"] == local for t in api(user, "/ai/tools"))
    run(local, {"term": 1}, reject=True)
    assert run(local, {"term": "ab"})["data"]["ui"]["rows"][0][1] == "2"
    print("PASS JS package / publication / installation / typed arguments / table", flush=True)
    download = api(user, prefix + "/" + str(draft["id"]) + "/download")
    with ZipFile(io.BytesIO(download)) as archive:
        manifest = json.loads(archive.read("manifest.json"))
    manifest.update(version="1.1.0", permissions=["storage"])
    api(author, prefix + "/upload", bundle(manifest, 'function run(ctx){const n=(ctx.storage.n || 0)+1; return {text:String(n),storage:{n:n}}}'))
    update = publish_install(api(author, prefix)[0])
    run(local, {"term": "ab"}, reject=True)
    for n in ["1", "2"]:
        assert run(update, {"term": "ab"})["data"]["text"] == n
    publish_install(draft)
    run(update, {"term": "ab"}, reject=True)
    print("PASS isolated storage / upgrade / rollback", flush=True)

    tools = api(author, prefix + "/discover", dict(endpoint=MCP))
    api(author, prefix + "/mcp", dict(id="mcp-count", name="MCP", version="1.0.0", description="test",
                                      permissions=["network"], endpoint=MCP, runtime="mcp", tools=tools))
    remote = publish_install(api(author, prefix)[0])
    assert not api(user, prefix)[0]["manifest"].get("endpoint")
    api(user, prefix + "/connections", dict(name="local", endpoint=MCP))
    connection = api(user, prefix + "/connections")[0]["id"]
    binding = prefix + "/" + remote.split(":")[1] + "/binding"
    args = dict(term="ab", text="abab")
    run(remote, args, reject=True)
    api(user, binding, dict(connectionId=connection), "PUT")
    old = run(remote, args)["data"]["confirmation"]
    release_id = remote.split(":")[1]
    api(user, prefix + "/" + release_id + "/install", method="DELETE")
    api(user, prefix + "/" + release_id + "/install", {"permissions": ["network"]}, "PUT")
    api(user, binding, dict(connectionId=connection), "PUT")
    run(remote, args, old, reject=True)
    preview = run(remote, args)
    assert preview["renderType"] == "preview"
    ticket = preview["data"]["confirmation"]
    run(remote, dict(term="ab", text="x"), ticket, reject=True)
    assert "2" in run(remote, args, ticket)["data"]["text"]
    run(remote, args, ticket, reject=True)
    print("PASS MCP discovery / registration / preview / invocation / replay rejection", flush=True)

    manifest.update(id="network", permissions=["network"], endpoint=NETWORK)
    api(author, prefix + "/upload", bundle(manifest, 'function run(ctx){if (ctx.response) return {text:String(ctx.response.count)}; return {request:{method:"POST",body:{text:"abab",term:ctx.args.term}}}}'))
    web = publish_install(api(author, prefix)[0])
    ticket = run(web, {"term": "ab"})["data"]["confirmation"]
    assert run(web, {"term": "ab"}, ticket)["data"]["text"] == "2"
    print("PASS JS host HTTP request / response", flush=True)

    with ThreadingHTTPServer(("127.0.0.1", 19766), Model) as server:
        threading.Thread(target=server.serve_forever, daemon=True).start()
        api(user, "/ai/config/save", dict(providerCode="custom", baseUrl="http://127.0.0.1:19766/v1",
                                           modelName="fixture", apiKey="local-fixture", defaultConfig=True))
        def agent(tool):
            return api(user, "/ai/tools/agent", dict(noteId=note, tools=[tool], goal="count"))
        answer = agent(local)
        assert answer["steps"] == [local] and answer["text"] == "tool result received"
        pending = agent(remote)["pending"]
        assert pending["toolId"] == remote
        params = dict(ticket=pending["ticket"], args=pending["args"])
        payload = dict(id=remote, noteId=note, params=params)
        params["confirmation"] = api(user, "/ai/tools/run", payload)["data"]["confirmation"]
        api(user, "/ai/tools/run", payload)
        resume = dict(ticket=pending["ticket"], noteId=note, tools=[remote])
        api(author, "/ai/tools/agent/resume", resume, reject=True)
        assert api(user, "/ai/tools/agent/resume", resume)["text"] == "tool result received"
        api(user, "/ai/tools/agent/resume", resume, reject=True)
        server.shutdown()
    api(user, prefix + "/" + str(draft["id"]) + "/install", method="DELETE")
    run(local, {"term": "ab"}, reject=True)
    assert api(user, prefix + "/logs") and not api(author, prefix + "/logs")
    print("PASS native tools / approved resume / no replay / uninstall / private logs", flush=True)

    def release(token, rid):
        return next(r for r in api(token, prefix) if r["id"] == rid)

    draft = release(author, draft["id"])
    route = prefix + "/" + str(draft["id"])
    assert draft["likeCount"] == 0 and draft["commentCount"] == 0 and draft["useCount"] == 1, draft
    state = api(user, route + "/like", method="POST")
    assert state == {"liked": True, "likeCount": 1}, state
    assert release(user, draft["id"])["liked"] is True
    assert api(user, route + "/like", method="POST") == {"liked": False, "likeCount": 0}
    api(user, route + "/like", method="POST")

    comment = api(user, route + "/comments", dict(content="  很好用  "))
    assert comment["content"] == "很好用" and comment["userName"]
    assert api(author, route + "/comments")[0]["id"] == comment["id"]
    api(author, prefix + "/comments/" + str(comment["id"]), method="DELETE")
    assert release(author, draft["id"])["commentCount"] == 0
    comment = api(user, route + "/comments", dict(content="再来一条"))
    api(user, prefix + "/comments/" + str(comment["id"]), method="DELETE")
    api(user, route + "/comments", dict(content=""), reject=True)
    api(user, route + "/comments", dict(content="x" * 1001), reject=True)
    print("PASS extension likes / comments / usage statistics / comment permissions", flush=True)

    private_manifest = dict(id="private-js", name="Private", description="test", version="1.0.0", runtime="js",
                            permissions=["selection.read"], tools=[dict(name="noop", description="noop",
                            inputSchema={"type": "object", "properties": {}})])
    api(author, prefix + "/upload", bundle(private_manifest, 'function run(ctx){return {text:"ok"}}'))
    private = next(r for r in api(author, prefix) if r["mine"] and r["manifest"]["id"] == "private-js")
    private_route = prefix + "/" + str(private["id"])
    api(user, private_route + "/like", method="POST", reject=True)
    api(author, private_route + "/like", method="POST", reject=True)
    api(author, private_route + "/comments", dict(content="hi"), reject=True)
    api(author, private_route, method="DELETE")
    assert not any(r["id"] == private["id"] for r in api(author, prefix))
    api(author, prefix + "/upload", bundle(dict(private_manifest, version="1.1.0"),
                                           'function run(ctx){return {text:"ok"}}'))
    second = next(r for r in api(author, prefix) if r["mine"] and r["manifest"]["id"] == "private-js")
    second_route = prefix + "/" + str(second["id"])
    api(author, second_route + "/install", {"permissions": ["selection.read"]}, "PUT")
    api(author, second_route, method="DELETE", reject=True)
    api(author, second_route + "/install", method="DELETE")
    api(author, second_route, method="DELETE")
    api(author, route, method="DELETE", reject=True)
    print("PASS unpublished social rejection / installed version guard / version deletion", flush=True)

    tool = api(author, "/ai/tools/mine", dict(toolId="fixture-tool", name="Fixture", description="test",
                                              renderType="text", systemPrompt="only answer in JSON", insertable=True))
    published = api(author, "/market", dict(sourceToolId=tool["id"], category=0, tags="test"))
    api(author, "/market/" + str(published["id"]) + "/status?published=false", method="PUT")
    assert api(author, "/market/" + str(published["id"]))["id"] == published["id"]
    api(user, "/market/" + str(published["id"]), reject=True)
    print("PASS legacy market author reads own withdrawn entry, others cannot", flush=True)


if __name__ == "__main__":
    if sys.argv[1:] != ["--test-instance"]:
        raise SystemExit("For disposable localhost:19765 test instances only. See PLUGINS.md.")
    main()
