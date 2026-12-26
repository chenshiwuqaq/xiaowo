package org.example.mynote.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.example.mynote.entity.UserDO;
import org.springframework.stereotype.Component;

import java.util.Set;

/**
 * mn_user.ai_feature_map 是已有的账户 JSON 列。AI 偏好与编辑区字体各自只合并允许的键，
 * 成长记录由服务端单独维护，不通过旧版资料接口下发或接收。
 */
@Component
@RequiredArgsConstructor
public class AccountPreferences {
    static final String GROWTH = "writingGrowthV1";
    static final String EDITOR_FONT = "editorFont";
    public static final Set<String> EDITOR_FONTS = Set.of("sans", "serif", "kai", "round", "mono");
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
        flags.remove(EDITOR_FONT);
        return flags.toString();
    }

    /** 读取编辑区字体标识；库里的旧值或损坏值按未设置处理。 */
    public String editorFont(String value) {
        var font = read(value).get(EDITOR_FONT);
        return font != null && font.isTextual() && EDITOR_FONTS.contains(font.asText()) ? font.asText() : null;
    }

    /** 字体标识与 AI 偏好共用账号 JSON，不改表结构；旧客户端不提交时保持原值。 */
    public void mergeEditorFont(UserDO user, String font) {
        if (font == null) return;
        var flags = read(user.getAiFeatureMap());
        flags.put(EDITOR_FONT, font);
        user.setAiFeatureMap(flags.toString());
    }
}
