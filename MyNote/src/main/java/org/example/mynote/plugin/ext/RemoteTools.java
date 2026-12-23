package org.example.mynote.plugin.ext;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.example.mynote.common.BizException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Streamable HTTP tool client. Sessions and request identifiers never cross invocations. */
@Component
public class RemoteTools {
    private static final String VERSION = "2025-11-25";
    private static final Set<String> SUPPORTED = Set.of(VERSION, "2025-06-18", "2025-03-26");
    private static final long BUDGET = Duration.ofSeconds(20).toNanos();
    private final ObjectMapper json;
    private final Set<String> allowed;
    private final PluginTransport transport;

    public RemoteTools(ObjectMapper json, @Value("${XIAOWO_PLUGIN_ENDPOINTS:}") String allowlist) {
        this.json = json;
        this.transport = new PluginTransport(json);
        this.allowed = Arrays.stream(allowlist.split(",")).map(String::strip)
                .filter(s -> !s.isBlank()).collect(Collectors.toUnmodifiableSet());
    }

    public void checkEndpoint(String endpoint) {
        if (endpoint == null || !allowed.contains(endpoint))
            throw new BizException("插件地址未列入部署端 XIAOWO_PLUGIN_ENDPOINTS");
        URI uri;
        try {
            uri = URI.create(endpoint);
        } catch (IllegalArgumentException e) {
            throw new BizException("插件地址格式无效");
        }
        boolean local = "http".equals(uri.getScheme()) && "127.0.0.1".equals(uri.getHost());
        if ((!local && !"https".equals(uri.getScheme())) || uri.getHost() == null
                || uri.getRawUserInfo() != null || uri.getRawFragment() != null || uri.getRawQuery() != null
                || uri.getPort() == 0 || uri.getPort() > 65535 || !uri.normalize().equals(uri)
                || !uri.getRawPath().matches("[a-zA-Z0-9/._~-]*")) {
            throw new BizException("请使用无凭据、参数或片段的 HTTPS 地址。本地示例仅允许 127.0.0.1");
        }
    }

    /** The same validation and exact URL are used for preview and dispatch. */
    public String destination(String endpoint, JsonNode request) {
        checkEndpoint(endpoint);
        if (request == null || !request.isObject()
                || !Set.of("GET", "POST").contains(request.path("method").asText())
                || (request.has("path") && !request.get("path").isTextual())
                || (request.hasNonNull("body") && (!request.get("body").isObject()
                    || !"POST".equals(request.path("method").asText())))) {
            throw new BizException("仅支持 GET 或带可选 JSON 对象的 POST");
        }
        String path = request.path("path").asText("");
        if (path.isEmpty()) return endpoint;
        if (!path.matches("/[a-zA-Z0-9/._~-]*") || path.startsWith("//"))
            throw new BizException("插件请求必须使用站内绝对路径");
        String target = URI.create(endpoint).resolve(path).toString();
        checkEndpoint(target);
        return target;
    }

    public JsonNode http(String endpoint, JsonNode request) {
        var builder = HttpRequest.newBuilder(URI.create(destination(endpoint, request)))
                .header("Accept", "application/json");
        if ("POST".equals(request.get("method").asText()))
            transport.post(builder, request.hasNonNull("body") ? request.get("body") : json.createObjectNode());
        return transport.exchange(builder, System.nanoTime() + BUDGET, PluginTransport.Mode.HTTP, null).data();
    }

    public ArrayNode discover(String endpoint) {
        return withSession(endpoint, session -> {
            var result = json.createArrayNode();
            var names = new HashSet<String>();
            var cursors = new HashSet<String>();
            var params = json.createObjectNode();
            for (int page = 0; page < 8; page++) {
                var data = session.request("tools/list", params);
                if (!data.path("tools").isArray()) throw new BizException("MCP 工具列表格式无效");
                for (var tool : data.get("tools")) {
                    String name = tool.path("name").asText("");
                    if (!tool.path("name").isTextual() || name.isBlank() || !names.add(name)
                            || !tool.path("inputSchema").isObject() || result.size() >= 128)
                        throw new BizException("MCP 工具定义无效、重名或超过 128 个");
                    result.add(tool);
                }
                if (!data.hasNonNull("nextCursor")) return result;
                String cursor = data.path("nextCursor").asText("");
                if (!data.path("nextCursor").isTextual() || cursor.isBlank() || !cursors.add(cursor))
                    throw new BizException("MCP 分页游标无效或重复");
                params.put("cursor", cursor);
            }
            throw new BizException("MCP 工具列表超过 8 页");
        });
    }

    public JsonNode call(String endpoint, String name, JsonNode args) {
        if (name == null || name.isBlank() || args == null || !args.isObject())
            throw new BizException("MCP 需要工具名称和 JSON 对象参数");
        var params = json.createObjectNode().put("name", name);
        params.set("arguments", args);
        return withSession(endpoint, session -> {
            var result = session.request("tools/call", params);
            if (result.path("isError").asBoolean()) throw new BizException("MCP 工具执行失败，请核对参数");
            if (!result.path("content").isArray() && !result.path("structuredContent").isObject())
                throw new BizException("MCP 工具结果格式无效");
            return result;
        });
    }

    private <T> T withSession(String endpoint, Function<Session, T> action) {
        checkEndpoint(endpoint);
        long deadline = System.nanoTime() + BUDGET;
        for (int attempt = 0; ; attempt++) {
            try (var session = new Session(URI.create(endpoint), deadline)) {
                session.initialize();
                return action.apply(session);
            } catch (PluginTransport.ExpiredSession e) {
                // Only a server's explicit 404 for an established session warrants renegotiation.
                if (attempt > 0) throw new BizException("MCP 会话已失效，请重新连接");
            }
        }
    }

    private final class Session implements AutoCloseable {
        final URI uri;
        final long deadline;
        String id;
        String version;
        int sequence;

        Session(URI uri, long deadline) {
            this.uri = uri;
            this.deadline = deadline;
        }

        HttpRequest.Builder headers() {
            var builder = HttpRequest.newBuilder(uri).header("Accept", "application/json, text/event-stream");
            if (id != null) builder.header("Mcp-Session-Id", id);
            if (version != null) builder.header("MCP-Protocol-Version", version);
            return builder;
        }

        void initialize() {
            var params = json.createObjectNode().put("protocolVersion", VERSION);
            params.putObject("capabilities");
            params.putObject("clientInfo").put("name", "xiaowo").put("version", "1.0.0");
            var info = request("initialize", params);
            String negotiated = info.path("protocolVersion").asText("");
            if (!SUPPORTED.contains(negotiated)) throw new BizException("MCP 服务的协议版本不兼容");
            version = negotiated;
            if (!info.path("capabilities").path("tools").isObject())
                throw new BizException("MCP 服务未声明工具能力");
            var ready = json.createObjectNode().put("jsonrpc", "2.0").put("method", "notifications/initialized");
            transport.exchange(transport.post(headers(), ready), deadline, PluginTransport.Mode.NOTIFY, id);
        }

        JsonNode request(String method, ObjectNode params) {
            var packet = json.createObjectNode().put("jsonrpc", "2.0").put("method", method).put("id", ++sequence);
            packet.set("params", params);
            var response = transport.exchange(transport.post(headers(), packet), deadline, PluginTransport.Mode.RPC, id);
            var message = response.data();
            if (!"2.0".equals(message.path("jsonrpc").asText()) || !message.path("id").isIntegralNumber()
                    || !message.path("id").asText().equals(Integer.toString(sequence))) {
                throw new BizException("MCP 响应与当前请求不匹配");
            }
            if (message.has("error")) {
                int code = message.path("error").path("code").asInt();
                throw new BizException("MCP " + method + " 调用出错，错误码 " + code);
            }
            if (!message.path("result").isObject()) throw new BizException("MCP 缺少有效结果");
            if (sequence == 1 && response.session() != null) {
                if (!response.session().matches("[!-~]{1,4096}")) throw new BizException("MCP 会话标识无效");
                id = response.session();
            }
            return message.get("result");
        }

        @Override
        public void close() {
            if (id == null) return;
            try {
                transport.exchange(headers().DELETE(), System.nanoTime() + Duration.ofSeconds(2).toNanos(),
                        PluginTransport.Mode.CLOSE, id);
            } catch (BizException | PluginTransport.ExpiredSession ignored) {
                // Servers may decline DELETE. Cleanup failure must not turn a successful write into a retry.
            }
        }
    }
}
