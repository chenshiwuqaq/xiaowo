package org.example.mynote.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * mn_user.ai_feature_map 是已有的账户 JSON 列。AI 偏好只合并各自允许的键，
 * 成长记录由服务端单独维护，不通过旧版资料接口下发或接收。
 */
@Component
@RequiredArgsConstructor
public class AccountPreferences {
    static final String GROWTH = "writingGrowthV1";
    private final ObjectMapper json;

    public ObjectNode read(String value) {
        if (value != null && !value.isBlank()) {
            try {
                if (json.readTree(value) instanceof ObjectNode root) return root;
            } catch (JsonProcessingException ignored) {
                // 与旧版一致，无法解析的早期插件设置使用默认值。
            }
        }
        return json.createObjectNode();
    }

    public String clientFlags(String value) {
        if (value == null) return null;
        var flags = read(value);
        flags.remove(GROWTH);
        return flags.toString();
    }
}
