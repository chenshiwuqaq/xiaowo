package org.example.mynote.plugin.ext;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.example.mynote.common.BizException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RemoteToolsTest {
    private final ObjectMapper json = new ObjectMapper();
    private final List<String> trace = new CopyOnWriteArrayList<>();
    private final AtomicInteger closes = new AtomicInteger();
    private HttpServer server;
    private String endpoint;
    private RemoteTools remote;
    private volatile boolean expire;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mcp", this::mcp);
        server.createContext("/echo", exchange -> {
            if (!exchange.getRequestMethod().equals("POST")) {
                exchange.getResponseHeaders().set("Location", "/mcp");
                exchange.sendResponseHeaders(302, -1);
                exchange.close();
                return;
            }
            send(exchange, "application/json", new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        });
        server.createContext("/large", e -> send(e, "application/json", "[" + " ".repeat(1 << 20) + "]"));
        server.createContext("/slow", e -> {
            e.getResponseHeaders().set("Content-Type", "application/json");
            e.sendResponseHeaders(200, 0);
            e.getResponseBody().write('[');
            e.getResponseBody().flush();
        });
        server.start();
        String origin = "http://127.0.0.1:" + server.getAddress().getPort();
        endpoint = origin + "/mcp";
        remote = new RemoteTools(json, endpoint + ", " + origin + "/echo," + origin + "/large");
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private void send(HttpExchange e, String type, String text) throws IOException {
        var data = text.getBytes(StandardCharsets.UTF_8);
        e.getResponseHeaders().set("Content-Type", type + "; charset=utf-8");
        e.sendResponseHeaders(200, data.length);
        try (var out = e.getResponseBody()) { out.write(data); }
    }

    private void mcp(HttpExchange e) throws IOException {
        var headers = e.getRequestHeaders();
        if (e.getRequestMethod().equals("DELETE")) {
            if ("demo".equals(headers.getFirst("Mcp-Session-Id"))) closes.incrementAndGet();
            e.sendResponseHeaders(204, -1);
            e.close();
            return;
        }
        var req = json.readTree(e.getRequestBody());
        var method = req.path("method").asText();
        trace.add(method);
        if (!headers.getFirst("Accept").contains("text/event-stream") ||
                (!method.equals("initialize") && (!"demo".equals(headers.getFirst("Mcp-Session-Id"))
                        || !"2025-06-18".equals(headers.getFirst("MCP-Protocol-Version"))))) {
            e.sendResponseHeaders(400, -1);
            e.close();
            return;
        }
        var response = json.createObjectNode().put("jsonrpc", "2.0").put("id", req.path("id").asInt());
        var result = response.putObject("result");
        switch (method) {
            case "initialize" -> {
                e.getResponseHeaders().set("Mcp-Session-Id", "demo");
                result.put("protocolVersion", "2025-06-18").putObject("capabilities").putObject("tools");
            }
            case "notifications/initialized" -> {
                e.sendResponseHeaders(req.has("id") ? 400 : 202, -1);
                e.close();
                return;
            }
            case "tools/list" -> {
                if (expire) {
                    expire = false;
                    e.sendResponseHeaders(404, -1);
                    e.close();
                    return;
                }
                boolean second = "p2".equals(req.path("params").path("cursor").asText());
                result.putArray("tools").addObject().put("name", second ? "two" : "one")
                        .putObject("inputSchema").put("type", "object");
                if (!second) result.put("nextCursor", "p2");
            }
            case "tools/call" -> {
                String name = req.path("params").path("name").asText();
                result.putArray("content").addObject().put("type", "text")
                        .put("text", req.path("params").path("arguments").path("word").asText());
                if ("mismatch".equals(name)) response.put("id", 99);
                if ("failed".equals(name)) result.put("isError", true);
                if ("invalid".equals(name)) {
                    response.remove("result");
                    response.putObject("error").put("code", -32602);
                }
                send(e, "text/event-stream", ": keep-alive\r\n\r\ndata: \r\n\r\n"
                        + "data: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\"}\n\n"
                        + "event: message\ndata: {\ndata: " + response.toString().substring(1) + "\n\n");
                return;
            }
            default -> throw new IOException("Unexpected method");
        }
        send(e, "application/json", response.toString());
    }

    @Test
    void discoverAndInvokeSeparateSessions() {
        var tools = remote.discover(endpoint);
        assertEquals(2, tools.size());
        assertEquals("two", tools.get(1).path("name").asText());
        var answer = remote.call(endpoint, "two", json.createObjectNode().put("word", "海岛"));
        assertEquals("海岛", answer.at("/content/0/text").asText());
        assertEquals(List.of("initialize", "notifications/initialized", "tools/list", "tools/list",
                "initialize", "notifications/initialized", "tools/call"), new ArrayList<>(trace));
        assertEquals(2, closes.get());
    }

    @Test
    void expiredSessionReinitializes() {
        expire = true;
        assertEquals(2, remote.discover(endpoint).size());
        assertEquals(2, trace.stream().filter("initialize"::equals).count());
    }

    @Test
    void rejectsMismatchesAndToolErrors() {
        for (var name : List.of("mismatch", "failed", "invalid")) {
            assertThrows(BizException.class, () -> remote.call(endpoint, name, json.createObjectNode()));
        }
        assertEquals(3, closes.get());
    }

    @Test
    void onlyApprovedDestinationsAndBoundedJson() {
        var req = json.createObjectNode().put("method", "POST").put("path", "/echo");
        req.putObject("body").put("topic", "报告");
        assertEquals(endpoint.replace("/mcp", "/echo"), remote.destination(endpoint, req));
        assertEquals(req.get("body"), remote.http(endpoint, req));
        req.remove("body");
        req.put("method", "GET");
        assertThrows(BizException.class, () -> remote.http(endpoint, req));
        assertTrue(trace.isEmpty());
        for (var path : List.of("/unknown", "//elsewhere", "/large", "/echo?q=test"))
            assertThrows(BizException.class, () -> remote.http(endpoint, req.put("path", path)));
        assertThrows(BizException.class, () -> remote.checkEndpoint("https://unlisted.example"));
        for (String url : List.of("https://example.test/?q=1", "http://example.test", "https://user@example.test")) {
            assertThrows(BizException.class, () -> new RemoteTools(json, url).checkEndpoint(url));
        }
    }

    @Test
    void deadlineClosesStalledBody() {
        var transport = new PluginTransport(json);
        var req = HttpRequest.newBuilder(URI.create(endpoint.replace("/mcp", "/slow")));
        long start = System.nanoTime();
        var error = assertThrows(BizException.class, () ->
                transport.exchange(req, start + 400_000_000L, PluginTransport.Mode.HTTP, null));
        assertTrue(error.getMessage().contains("超时"));
        assertTrue(System.nanoTime() - start < 3_000_000_000L);
    }
}
