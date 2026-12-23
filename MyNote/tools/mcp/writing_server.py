"""Local writing demo. Uses Python 3.9+ standard library only. No samples or note bodies are logged."""
import argparse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import zipfile


TOOL = {
    "name": "count_terms",
    "description": "统计指定词语在文本中出现的次数，区分大小写，匹配不重叠。",
    "inputSchema": {
        "type": "object",
        "properties": {
            "text": {"type": "string", "description": "要分析的文本"},
            "term": {"type": "string", "description": "要统计的词语"},
        },
        "required": ["text", "term"],
    },
    "annotations": {"readOnlyHint": True, "openWorldHint": False},
}


def count_terms(args):
    if not isinstance(args, dict):
        raise ValueError()
    text, term = args.get("text"), args.get("term")
    if not isinstance(text, str) or not isinstance(term, str) or not term:
        raise ValueError()
    return {"count": text.count(term)}


class Handler(BaseHTTPRequestHandler):
    def reply(self, status, data=None):
        payload = b"" if data is None else json.dumps(data, ensure_ascii=False).encode("utf8")
        self.send_response(status)
        if payload:
            self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def do_GET(self):
        self.reply(405)

    def do_POST(self):
        if self.headers.get("Origin") or self.headers.get("Host") != f"127.0.0.1:{self.server.server_port}":
            return self.reply(403)
        if self.path not in ("/mcp", "/count"):
            return self.reply(404)
        try:
            size = int(self.headers.get("Content-Length", "0"))
            if size <= 0 or size > 262144:
                return self.reply(413)
            message = json.loads(self.rfile.read(size))
            if not isinstance(message, dict):
                return self.reply(400)
            if self.path == "/count":
                return self.reply(200, count_terms(message))
        except (ValueError, RecursionError):
            return self.reply(400)
        method, params = message.get("method"), message.get("params", {})
        if message.get("jsonrpc") != "2.0" or not isinstance(params, dict):
            return self.reply(400)
        if "id" not in message:
            return self.reply(202)
        response = {"jsonrpc": "2.0", "id": message["id"]}
        if method == "initialize":
            response["result"] = {
                "protocolVersion": "2025-11-25",
                "capabilities": {"tools": {}},
                "serverInfo": {"name": "writing-demo", "version": "1.0.0"},
            }
        elif method == "tools/list":
            response["result"] = {"tools": [TOOL]}
        elif method == "tools/call" and params.get("name") == TOOL["name"]:
            try:
                result = count_terms(params.get("arguments"))
                response["result"] = {
                    "content": [{"type": "text", "text": f"该词出现 {result['count']} 次。"}],
                    "structuredContent": result,
                }
            except ValueError:
                response["error"] = {"code": -32602, "message": "Expected text and a nonempty term"}
        elif method == "ping":
            response["result"] = {}
        else:
            response["error"] = {"code": -32601, "message": "Method not found"}
        self.reply(200, response)


def pack(target):
    manifest = {
        "id": "writing-count",
        "name": "关键词计数",
        "description": "通过本机 MCP 示例服务统计词频。",
        "version": "1.0.0",
        "runtime": "mcp",
        "permissions": ["network"],
        "endpoint": "http://127.0.0.1:8765/mcp",
        "tools": [{key: TOOL[key] for key in ("name", "description", "inputSchema")}],
    }
    with zipfile.ZipFile(target, "x", compression=zipfile.ZIP_DEFLATED) as archive:
        archive.writestr("manifest.json", json.dumps(manifest, indent=2, ensure_ascii=False))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--pack", metavar="OUT.zip", help="Create a new plugin ZIP and exit")
    options = parser.parse_args()
    if options.pack:
        pack(options.pack)
        raise SystemExit
    with ThreadingHTTPServer(("127.0.0.1", 8765), Handler) as server:
        print("Listening at http://127.0.0.1:8765/mcp and /count", flush=True)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass
