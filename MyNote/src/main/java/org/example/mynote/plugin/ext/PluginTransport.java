package org.example.mynote.plugin.ext;

import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.mynote.common.BizException;

import java.io.BufferedReader;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Only RemoteTools may dispatch approved URIs. No redirects, credentials, cookies or arbitrary headers. */
final class PluginTransport {
    private static final int MAX_RESPONSE = 1 << 20;
    private static final int MAX_REQUEST = 1 << 18;
    private static final ScheduledThreadPoolExecutor DEADLINES = new ScheduledThreadPoolExecutor(1, task -> {
        var thread = new Thread(task, "plugin-response-deadline");
        thread.setDaemon(true);
        return thread;
    });

    static {
        DEADLINES.setRemoveOnCancelPolicy(true);
    }

    enum Mode { HTTP, RPC, NOTIFY, CLOSE }
    record Reply(JsonNode data, String session) {}
    static class ExpiredSession extends RuntimeException {}

    private final ObjectMapper json;
    private final HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(4)).build();

    PluginTransport(ObjectMapper json) {
        this.json = json;
    }

    HttpRequest.Builder post(HttpRequest.Builder builder, JsonNode body) {
        try {
            byte[] bytes = json.writeValueAsBytes(body);
            if (bytes.length > MAX_REQUEST) throw new BizException("插件请求超过 256 KiB");
            return builder.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(bytes));
        } catch (IOException e) {
            throw new BizException("插件请求编码失败");
        }
    }

    Reply exchange(HttpRequest.Builder builder, long deadline, Mode mode, String session) {
        try {
            long left = deadline - System.nanoTime();
            if (left <= 0) throw new HttpTimeoutException("plugin");
            var response = client.send(builder.timeout(Duration.ofNanos(left)).build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            try (var body = response.body()) {
                if (mode == Mode.CLOSE) return new Reply(json.nullNode(), null);
                int status = response.statusCode();
                if (status == 404 && session != null) throw new ExpiredSession();
                if (status < 200 || status > 299) throw new BizException("插件服务 HTTP 状态码 " + status);
                if (mode == Mode.NOTIFY || (mode == Mode.HTTP && status == 204))
                    return new Reply(json.nullNode(), null);
                String type = response.headers().firstValue("Content-Type").orElse("")
                        .split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
                // HttpRequest.timeout covers the headers, not ofInputStream's subsequent reads.
                var watchdog = DEADLINES.schedule(() -> {
                    try { body.close(); } catch (IOException ignored) { }
                }, deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                try {
                    var input = new LimitedStream(body);
                    JsonNode result;
                    if (mode == Mode.RPC && type.equals("text/event-stream")) {
                        result = readSse(input);
                    } else if (type.equals("application/json") || (mode == Mode.HTTP && type.endsWith("+json"))) {
                        result = parse(input.readAllBytes());
                    } else {
                        throw new BizException("插件服务未返回支持的 JSON 或 MCP 事件流");
                    }
                    if (System.nanoTime() >= deadline) throw new HttpTimeoutException("plugin");
                    return new Reply(result, response.headers().firstValue("Mcp-Session-Id").orElse(null));
                } finally {
                    watchdog.cancel(false);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException("插件调用已中断，请先核对远程操作结果");
        } catch (IOException e) {
            if (e instanceof HttpTimeoutException || System.nanoTime() >= deadline)
                throw new BizException("插件调用超时，请先核对远程操作结果");
            throw new BizException("插件服务连接失败或响应格式错误");
        }
    }

    private JsonNode readSse(InputStream input) throws IOException {
        var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
        var data = new StringBuilder();
        for (String line; (line = reader.readLine()) != null;) {
            if (line.startsWith("data:")) {
                data.append(line.substring(line.startsWith("data: ") ? 6 : 5)).append('\n');
            } else if (line.isEmpty() && !data.isEmpty()) {
                if (!data.toString().isBlank()) {
                    var message = parse(data.toString().getBytes(StandardCharsets.UTF_8));
                    if (message.has("result") || message.has("error")) return message;
                }
                data.setLength(0);
            }
        }
        throw new BizException("MCP 事件流结束，未收到工具结果");
    }

    private JsonNode parse(byte[] bytes) throws IOException {
        // Reject excessively nested values before building a tree or passing it to other serializers.
        try (var parser = json.getFactory().createParser(bytes)) {
            int depth = 0, roots = 0;
            for (JsonToken token; (token = parser.nextToken()) != null;) {
                if (depth == 0) roots++;
                if (token.isStructStart()) depth++;
                if (token.isStructEnd()) depth--;
                if (depth > 64) throw new BizException("插件响应层级超过 64");
            }
            if (roots != 1) throw new BizException("插件响应必须为单个 JSON 值");
        }
        return json.readTree(bytes);
    }

    /** Count bytes before decoding, including ignored SSE comments and notifications. */
    private static final class LimitedStream extends FilterInputStream {
        private int remaining = MAX_RESPONSE;

        LimitedStream(InputStream input) { super(input); }

        private void count(int amount) {
            if (amount > 0 && (remaining -= amount) < 0) throw new BizException("插件响应超过 1 MiB");
        }

        @Override public int read() throws IOException {
            int value = super.read();
            if (value != -1) count(1);
            return value;
        }

        @Override public int read(byte[] bytes, int offset, int length) throws IOException {
            int read = super.read(bytes, offset, Math.min(length, remaining + 1));
            count(read);
            return read;
        }
    }
}
