package org.example.mynote.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.example.mynote.entity.UserDO;
import org.springframework.stereotype.Component;

import org.example.mynote.vo.NoteTypes;
import org.example.mynote.common.BizException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * mn_user.ai_feature_map 是已有的账户 JSON 列。AI 偏好与编辑区字体各自只合并允许的键，
 * 成长记录由服务端单独维护，不通过旧版资料接口下发或接收。
 */
@Component
@RequiredArgsConstructor
public class AccountPreferences {
    private static final String TYPES = "noteTypesV1";
    private static final String GUIDE = "welcomeStepV1";
    private static final int GUIDE_STEPS = 6;
    static final String GROWTH = "writingGrowthV1";
    static final String EDITOR_FONT = "editorFont";
    public static final Set<String> EDITOR_FONTS = Set.of(
            "sans", "serif", "kai", "round", "mono", "mashan", "xiaowei", "kuaile",
            "fangsong", "deng", "hei", "lishu", "xingkai", "zhongsong", "xinwei", "georgia");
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
        flags.remove(TYPES);
        flags.remove(EDITOR_FONT);
        flags.remove(GUIDE);
        return flags.toString();
    }

    /** 仅注册时写入。没有进度表示老用户，或已经完成、跳过引导。 */
    public void startGuide(UserDO user) {
        user.setAiFeatureMap(read(user.getAiFeatureMap()).put(GUIDE, 1).toString());
    }

    public int guideStep(String value) {
        int step = read(value).path(GUIDE).asInt(0);
        return step > 0 && step <= GUIDE_STEPS ? step : 0;
    }

    public int moveGuide(UserDO user, int step) {
        if (step < 0 || step > GUIDE_STEPS) throw new BizException("无效的引导步骤");
        // 已经结束时忽略其他设备上迟到的进度更新。
        if (guideStep(user.getAiFeatureMap()) == 0) return 0;
        var root = read(user.getAiFeatureMap());
        if (step == 0) root.remove(GUIDE);
        else root.put(GUIDE, step);
        user.setAiFeatureMap(root.toString());
        return step;
    }

    public NoteTypes noteTypes(String value) {
        var root = read(value);
        if (root.has(TYPES)) {
            try {
                return json.treeToValue(root.get(TYPES), NoteTypes.class);
            } catch (JsonProcessingException e) {
                throw new BizException("无法读取笔记类型");
            }
        }
        return new NoteTypes(4, List.of(
                legacy(root, 1, "科研", "research", "references"),
                legacy(root, 2, "生活", "life", "knowledge"),
                legacy(root, 3, "小说", "creation", "knowledge"),
                legacy(root, 4, "随笔", "general", null)));
    }

    // 旧版扩展对四种类型都可见。用户首次保存该类型时才转为明确的插件清单。
    private NoteTypes.Entry legacy(ObjectNode root, int id, String name, String mode, String initial) {
        var plugins = new LinkedHashSet<String>();
        if (initial != null) plugins.add(initial);
        root.path(Integer.toString(id)).fields().forEachRemaining(entry -> {
            if (!entry.getValue().isBoolean()) return;
            if (entry.getValue().booleanValue()) plugins.add(entry.getKey());
            else plugins.remove(entry.getKey());
        });
        return new NoteTypes.Entry(id, name, mode, List.copyOf(plugins), true);
    }

    public void saveNoteTypes(UserDO user, NoteTypes types) {
        var root = read(user.getAiFeatureMap());
        root.set(TYPES, json.valueToTree(types));
        String value = root.toString();
        // TEXT 最大 65535 字节，为其他偏好和成长记录保留空间。
        if (value.getBytes(StandardCharsets.UTF_8).length > 60000) {
            throw new BizException("类型配置过大，请减少所选插件");
        }
        user.setAiFeatureMap(value);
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
