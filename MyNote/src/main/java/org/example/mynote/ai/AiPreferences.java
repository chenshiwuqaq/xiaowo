package org.example.mynote.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.example.mynote.common.BizException;
import org.example.mynote.dao.AiConfigDAO;
import org.example.mynote.dto.SettingsDTO;
import org.example.mynote.entity.UserDO;
import org.springframework.stereotype.Component;

import java.util.Set;

/** 保留已有的 1~4 类插件开关，按分区合并，旧客户端保存时不会清空模型分配。 */
@Component
public class AiPreferences {
    public static final Set<String> ACTIONS = Set.of("continue", "polish", "expand", "shrink",
            "title", "summary", "consistency", "name", "ending");
    private static final Set<String> OTHER = Set.of("completion", "chat", "suggest", "diagram", "reference", "agent");

    private final ObjectMapper json;
    private final AiConfigDAO configs;

    public AiPreferences(ObjectMapper json, AiConfigDAO configs) {
        this.json = json;
        this.configs = configs;
    }

    private ObjectNode read(String value) {
        if (value != null && !value.isBlank()) {
            try {
                if (json.readTree(value) instanceof ObjectNode root) return root;
            } catch (JsonProcessingException ignored) {
                // 兼容早期损坏的插件开关
            }
        }
        return json.createObjectNode();
    }

    public Long modelId(String value, String feature) {
        var id = read(value).path("models").path(feature);
        if (id.isMissingNode()) return null;
        if (!id.isIntegralNumber() || !id.canConvertToLong()) throw unavailable();
        return id.longValue();
    }

    public static BizException unavailable() {
        return new BizException("该功能指定的模型不可用，请到「个人设置 → AI 模型」重新选择");
    }

    public void merge(UserDO user, SettingsDTO dto) {
        var root = read(user.getAiFeatureMap());
        if (dto.getAiFeatureMap() != null) {
            var flags = read(dto.getAiFeatureMap());
            for (String type : Set.of("1", "2", "3", "4")) {
                if (flags.path(type).isObject()) root.set(type, flags.get(type));
            }
        }
        if (dto.getAiToolbar() != null) root.put("toolbar", dto.getAiToolbar());
        if (dto.getAiAutomatic() != null) root.put("automatic", dto.getAiAutomatic());
        if (dto.getFeatureModels() != null) {
            var models = root.get("models") instanceof ObjectNode node ? node : root.putObject("models");
            dto.getFeatureModels().forEach((feature, id) -> {
                if (!ACTIONS.contains(feature) && !OTHER.contains(feature)) throw new BizException("未知的 AI 功能");
                if (id == null) {
                    models.remove(feature);
                    return;
                }
                var config = configs.findFirstByIdAndUserId(id, user.getId());
                if (config == null || !Boolean.TRUE.equals(config.getEnabled())
                        || config.getApiKey() == null || config.getApiKey().isBlank()) throw unavailable();
                models.put(feature, id);
            });
        }
        user.setAiFeatureMap(root.toString());
    }
}
