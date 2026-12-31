package org.example.mynote.plugin.ext;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import org.example.mynote.common.BizException;
import java.util.*;
import org.example.mynote.plugin.PluginSpec;
import org.example.mynote.plugin.PluginSpec.Field;

public record Manifest(String id, String name, String description, String version, String runtime,
                       Set<String> permissions, String endpoint, List<Tool> tools, V2Package.Plan platform) {
    public Manifest(String id,String name,String description,String version,String runtime,Set<String> permissions,String endpoint,List<Tool> tools) {
        this(id,name,description,version,runtime,permissions,endpoint,tools,null);
    }
    public boolean v2() { return "v2".equals(runtime); }
    public boolean workflow(String tool) {
        return !v2() || platform.tools().stream().anyMatch(t->t.id().equals(tool) && t.workflow());
    }
    void metadata() {
        if (id == null || !id.matches("[a-z][a-z0-9_-]{0,63}")) throw new BizException("无效的插件 ID");
        if (version == null || !version.matches("(0|[1-9][0-9]{0,8})([.](0|[1-9][0-9]{0,8})){2}"))
            throw new BizException("版本请使用 1.0.0 格式");
        if (name == null || name.isBlank() || name.length()>100 || description==null || description.length()>1000)
            throw new BizException("插件名称或说明格式错误");
    }
    private static final Set<String> KNOWN = Set.of("note.read", "selection.read", "ui", "storage", "network");

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Tool(String name, String description, JsonNode inputSchema, JsonNode outputSchema, List<Field> outputs) {
        public Tool(String name,String description,JsonNode inputSchema) {this(name,description,inputSchema,null,null);}
        public Tool {if (outputSchema!=null && outputSchema.isNull()) outputSchema=null; outputs=outputs==null?List.of():outputs;}
        public Map<String,JsonNode> extract(JsonNode data,String text) {
            var result=new LinkedHashMap<String,JsonNode>();
            for (var f:outputs) {
                var value="text".equals(f.source()) ? com.fasterxml.jackson.databind.node.TextNode.valueOf(text)
                        : data==null ? null : data.get(f.key());
                if (f.open() && value!=null && value.isTextual() && value.asText().isBlank())
                    throw new BizException(f.label()+" ("+f.key()+") 没有返回文本");
                f.validate(value);
                if (f.open()) result.put(f.key(),value);
            }
            return result;
        }
    }

    public Manifest endpoint(String address) {return new Manifest(id,name,description,version,runtime,permissions,address,tools);}
    public static JsonNode portableSchema(JsonNode schema) {
        if (schema==null) return null;
        var clean=schema.deepCopy();
        stripExamples(clean,false);
        return clean;
    }
    private static void stripExamples(JsonNode node,boolean properties) {
        if (node instanceof com.fasterxml.jackson.databind.node.ObjectNode object) {
            if (!properties) object.remove(List.of("default","examples","example"));
            object.fields().forEachRemaining(e->stripExamples(e.getValue(),!properties && "properties".equals(e.getKey())));
        } else if (node.isArray()) node.forEach(child->stripExamples(child,false));
    }
    public Manifest portable() {
        if (v2()) return this;
        var shared=tools.stream().map(t->new Tool(t.name,t.description,portableSchema(t.inputSchema),
                portableSchema(t.outputSchema),t.outputs.stream().filter(Field::open).toList())).toList();
        return new Manifest(id,name,description,version,runtime,permissions,"mcp".equals(runtime)?null:endpoint,shared);
    }
    public static String type(JsonNode schema) {
        return switch (schema.path("type").asText()) {
            case "number","integer" -> "number";
            case "string" -> "text";
            case "boolean" -> "boolean";
            case "array" -> "string".equals(schema.path("items").path("type").asText())?"list":"unsupported";
            default -> "unsupported";
        };
    }

    public boolean allows(String permission) { return permissions.contains(permission); }

    public void validate() {
        if (platform!=null) throw new BizException("请使用 V2 压缩包");
        metadata();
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
            PluginSpec.fields(t.outputs,false);
            if (allows("storage") && t.outputs.stream().anyMatch(Field::open))
                throw new BizException("读取私有存储的 JS 工具不能开放结果，请单独创建纯数据处理工具");
            for (var f:t.outputs) {
                if ("text".equals(f.key()) && !"text".equals(f.type())) throw new BizException("text 为保留文本字段");
                if ("text".equals(f.source())) {
                    if (!f.type().equals("text")) throw new BizException("文本输出类型错误");
                } else {
                    if (!f.key().equals(f.source())) throw new BizException("输出字段须与返回键一致");
                    if ("mcp".equals(runtime) && (t.outputSchema==null ||
                            !type(t.outputSchema.path("properties").path(f.key())).equals(f.type())))
                        throw new BizException("MCP 未声明此输出字段："+f.key());
                }
            }
        }
    }
}
