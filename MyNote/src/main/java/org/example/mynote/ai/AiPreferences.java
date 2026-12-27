package org.example.mynote.ai;

import org.example.mynote.service.AccountPreferences;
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

    private final AccountPreferences account;
    private final AiConfigDAO configs;

    public AiPreferences(AccountPreferences account, AiConfigDAO configs) {
        this.account = account;
        this.configs = configs;
    }

    public Long modelId(String value, String feature) {
        var id = account.read(value).path("models").path(feature);
        if (id.isMissingNode()) return null;
        if (!id.isIntegralNumber() || !id.canConvertToLong()) throw unavailable();
        return id.longValue();
    }

    public boolean automatic(String value) {
        return account.read(value).path("automatic").booleanValue();
    }

    public static BizException unavailable() {
        return new BizException("该功能指定的模型不可用，请到「个人设置 → AI 模型」重新选择");
    }

    public void merge(UserDO user, SettingsDTO dto) {
        var root = account.read(user.getAiFeatureMap());
        if (dto.getAiFeatureMap() != null) {
            var flags = account.read(dto.getAiFeatureMap());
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
