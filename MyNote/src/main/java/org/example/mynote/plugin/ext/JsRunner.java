package org.example.mynote.plugin.ext;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.mynote.common.BizException;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.*;

/** One fresh bounded child per request. Only trusted interpreter files are executable. */
@Component
public class JsRunner {
    private static final int MAX_REPLY = 131072;
    private final Semaphore workers = new Semaphore(4);
    private final ObjectMapper json;
    private final String node;
    private volatile Path directory;

    public JsRunner(ObjectMapper json) {
        this.json = json;
        this.node = System.getenv().getOrDefault("XIAOWO_NODE", "node");
    }

    public void validate(String code) {
        invoke(code, json.createObjectNode(), true);
    }

    public JsonNode run(String code, JsonNode ctx) {
        if (ctx == null || !ctx.isObject()) throw new BizException("插件上下文必须是对象");
        JsonNode result = invoke(code, ctx, false);
        if (!result.path("text").isTextual() && !result.has("request")) {
            throw new BizException("插件须返回 text 或 request");
        }
        for (String key : new String[]{"storage", "request", "ui", "outputs"}) {
            if (result.has(key) && !result.get(key).isObject()) throw new BizException(key + " 必须是对象");
        }
        return result;
    }

    private JsonNode invoke(String code, JsonNode ctx, boolean validateOnly) {
        if (code == null || code.isBlank() || code.length() > 131072) {
            throw new BizException("脚本不能为空或超过 131072 字符");
        }
        if (!workers.tryAcquire()) throw new BizException("插件运行队列已满，请稍后重试");
        Process worker = null;
        try {
            byte[] payload = json.writeValueAsBytes(Map.of("code", code, "ctx", ctx, "validateOnly", validateOnly));
            if (payload.length > 1048576) throw new BizException("插件输入超过 1 MiB");
            Path dir = runtime();
            var builder = new ProcessBuilder(node, "--permission", "--allow-fs-read=" + dir,
                    "--disallow-code-generation-from-strings", "--disable-proto=throw", "--no-addons",
                    "--max-old-space-size=48", "--max-semi-space-size=2", dir.resolve("worker.cjs").toString());
            builder.directory(dir.toFile());
            builder.environment().clear();
            builder.redirectError(ProcessBuilder.Redirect.DISCARD);
            worker = builder.start();
            Process child = worker;
            // Bound pipe writes too: a child that fails to read stdin must not hold a server thread.
            var exchange = new FutureTask<>(() -> {
                try (var input = child.getOutputStream()) {
                    input.write(payload);
                }
                try (var output = child.getInputStream()) {
                    return output.readNBytes(MAX_REPLY + 1);
                }
            });
            Thread io = new Thread(exchange, "xw-js-pipes");
            io.setDaemon(true);
            io.start();
            byte[] bytes = exchange.get(4, TimeUnit.SECONDS);
            if (bytes.length == 0 || bytes.length > MAX_REPLY || !child.waitFor(1, TimeUnit.SECONDS)
                    || child.exitValue() != 0) {
                throw new BizException("脚本超出运行限制或 Node.js 版本不兼容，请检查 Node.js 22.18+");
            }
            JsonNode envelope = json.readTree(bytes);
            if (envelope.has("error")) throw new BizException("JS 插件：" + envelope.path("error").asText());
            if (!envelope.path("result").isObject()) throw new BizException("脚本返回值无效");
            return envelope.get("result");
        } catch (TimeoutException e) {
            throw new BizException("插件运行超时");
        } catch (IOException | ExecutionException e) {
            throw new BizException("无法启动插件解释器，请检查 Node.js 22.18+ 和 XIAOWO_NODE");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException("插件运行已中断");
        } finally {
            if (worker != null && worker.isAlive()) worker.destroyForcibly();
            workers.release();
        }
    }

    private synchronized Path runtime() throws IOException {
        if (directory == null) {
            Path path = Files.createTempDirectory("xiaowo-js-").toAbsolutePath();
            path.toFile().deleteOnExit();
            for (String file : new String[]{"worker.cjs", "acorn.cjs"}) {
                try (var input = new ClassPathResource("xw-runtime/" + file).getInputStream()) {
                    Files.copy(input, path.resolve(file));
                    path.resolve(file).toFile().deleteOnExit();
                }
            }
            directory = path;
        }
        return directory;
    }
}
