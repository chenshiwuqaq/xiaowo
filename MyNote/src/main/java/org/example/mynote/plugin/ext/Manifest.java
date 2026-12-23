package org.example.mynote.plugin.ext;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import org.example.mynote.common.BizException;
import java.util.*;

public record Manifest(String id, String name, String description, String version, String runtime,
                       Set<String> permissions, String endpoint, List<Tool> tools) {
    private static final Set<String> KNOWN = Set.of("note.read", "selection.read", "ui", "storage", "network");

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Tool(String name, String description, JsonNode inputSchema) {}

    public boolean allows(String permission) { return permissions.contains(permission); }

    public void validate() {
        if (id == null || !id.matches("[a-z][a-z0-9_-]{0,63}")) throw new BizException("插件 ID 请以小写字母开头，仅使用小写字母、数字、短横线或下划线");
        if (version == null || !version.matches("(0|[1-9][0-9]{0,8})(\\.(0|[1-9][0-9]{0,8})){2}"))
            throw new BizException("版本请使用 1.0.0 格式");
        if (name == null || name.isBlank() || name.length() > 100 || description == null || description.length() > 1000)
            throw new BizException("插件名称或说明格式错误");
        if (!"js".equals(runtime) && !"mcp".equals(runtime)) throw new BizException("运行类型必须为 js 或 mcp");
        if (permissions == null || permissions.stream().anyMatch(Objects::isNull) || !KNOWN.containsAll(permissions))
            throw new BizException("插件权限未知");
        if (allows("network") != (endpoint != null && !endpoint.isBlank()) ||
                ("mcp".equals(runtime) && !permissions.equals(Set.of("network"))))
            throw new BizException("联网插件需要 endpoint 和 network 权限，MCP 只支持 network 权限");
        if (tools == null || tools.isEmpty() || tools.size() > 32) throw new BizException("每个插件支持 1 至 32 个工具");
        Set<String> names = new HashSet<>();
        for (var t : tools) {
            if (t == null || t.name == null || !t.name.matches("[a-zA-Z0-9_.-]{1,64}") || !names.add(t.name)
                    || t.description == null || t.description.length() > 2000)
                throw new BizException("工具名重复、格式错误或缺少说明");
            Arguments.checkSchema(t.inputSchema);
        }
    }
}
