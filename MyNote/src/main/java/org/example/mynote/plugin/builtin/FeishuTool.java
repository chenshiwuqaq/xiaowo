package org.example.mynote.plugin.builtin;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.mynote.common.BizException;
import org.example.mynote.common.ResultCode;
import org.example.mynote.plugin.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.function.Function;

@Component
public class FeishuTool {
    private final ObjectMapper json;
    private final HttpClient client;
    private final Function<String, String> env;
    private final Map<Long, Preview> pending = new LinkedHashMap<>();
    private record Preview(UUID token, Long noteId, String destination, String label, String text, long expires) {}

    @Autowired
    public FeishuTool(ObjectMapper json) {
        this(json, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build(), System::getenv);
    }

    FeishuTool(ObjectMapper json, HttpClient client, Function<String, String> env) {
        this.json = json;
        this.client = client;
        this.env = env;
    }

    public AiToolResult previewOrSend(Long user, AiToolRequest request, String text) {
        String hook = env.apply("XIAOWO_FEISHU_WEBHOOK_" + user);
        String label = env.apply("XIAOWO_FEISHU_GROUP_" + user);
        if (hook == null || !hook.matches("https://open\\.feishu\\.cn/open-apis/bot/v2/hook/[a-zA-Z0-9_-]+")
                || label == null || label.isBlank()) {
            throw error("请先为账号 " + user + " 配置飞书群名与机器人 Webhook");
        }

        try {
            byte[] body = json.writeValueAsBytes(Map.of("msg_type", "text", "content", Map.of("text", text)));
            if (body.length > 20000) throw error("消息超过 20,000 字节，请缩短笔记后再发送");
            synchronized (pending) {
                long now = System.currentTimeMillis();
                pending.values().removeIf(item -> item.expires() <= now);
                Object token = request.getParams().get("confirmation");
                if (token == null) {
                    if (pending.size() >= 512) pending.remove(pending.keySet().iterator().next());
                    var item = new Preview(UUID.randomUUID(), request.getNoteId(), hook, label, text, now + 120000);
                    pending.put(user, item);
                    return AiToolResult.preview(label, text, item.token().toString());
                }
                var item = pending.get(user);
                if (item == null || !item.token().toString().equals(token) || !item.noteId().equals(request.getNoteId())
                        || !item.destination().equals(hook) || !item.label().equals(label) || !item.text().equals(text)) {
                    throw error("预览已失效或笔记发生变化，请重新预览");
                }
                pending.remove(user);
            }
            var post = HttpRequest.newBuilder(URI.create(hook)).timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
            var response = client.send(post, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200 || json.readTree(response.body()).path("code").asInt(-1) != 0)
                throw error("飞书未确认成功，请检查群消息和机器人配置");
            return AiToolResult.text("飞书已接收，目标群为 " + label, "", false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw error("发送中断，请先核对群消息");
        } catch (IOException e) {
            throw error("无法确认发送结果，请先核对群消息，避免重复发送");
        }
    }

    private BizException error(String message) { return new BizException(ResultCode.BIZ_LIMIT, message); }
}
