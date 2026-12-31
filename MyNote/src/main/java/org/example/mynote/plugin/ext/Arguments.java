package org.example.mynote.plugin.ext;

import com.fasterxml.jackson.databind.JsonNode;
import org.example.mynote.common.BizException;
import java.util.List;
import java.util.Set;

/** Supported input schema profile. Unsupported constraints fail at publication. */
public final class Arguments {
    private static final Set<String> TYPES = Set.of("integer","number","boolean","string","array","object","null");
    private static final Set<String> KEYS = Set.of("$schema","title","description","type","default","examples","properties",
            "required","additionalProperties","items","enum","minimum","maximum","minLength","maxLength","minItems","maxItems");
    private Arguments() {}

    static void checkSchema(JsonNode schema) {
        if (schema == null || !"object".equals(schema.path("type").asText())) throw new BizException("工具参数必须为 object");
        check(schema, 0);
    }

    private static void check(JsonNode s, int depth) {
        if (depth > 8 || !TYPES.contains(s.path("type").asText())) throw new BizException("参数定义过深或缺少有效 type");
        s.fieldNames().forEachRemaining(k -> {
            if (!KEYS.contains(k)) throw new BizException("暂不支持此参数约束：" + k);
        });
        if (s.has("properties") && !s.get("properties").isObject() || s.has("required") && !s.get("required").isArray()
                || s.has("additionalProperties") && !s.get("additionalProperties").isBoolean()
                || s.has("enum") && !s.get("enum").isArray()) throw new BizException("工具参数定义格式错误");
        for (var k : List.of("minimum","maximum","minLength","maxLength","minItems","maxItems")) {
            if (!s.has(k)) continue;
            JsonNode bound = s.get(k);
            if (!bound.isNumber() || !Double.isFinite(bound.asDouble()) ||
                    (!k.equals("minimum") && !k.equals("maximum") && (!bound.isIntegralNumber() || bound.asLong()<0)))
                throw new BizException("无效的工具参数范围 " + k);
        }
        for (var k : s.path("required")) if (!k.isTextual() || !s.path("properties").has(k.textValue()))
            throw new BizException("必填参数缺少定义");
        s.path("properties").fields().forEachRemaining(f -> {
            if (Set.of("__proto__", "constructor", "prototype").contains(f.getKey())) throw new BizException("请修改保留参数名");
            check(f.getValue(), depth + 1);
        });
        if (s.has("items")) check(s.get("items"), depth + 1);
    }

    public static void validate(JsonNode schema, JsonNode args) {
        if (args == null || !args.isObject() || args.toString().length() > 65536) throw new BizException("参数应为不超过 64K 字符的对象");
        validate(schema, args, "args");
    }

    static void result(JsonNode schema,JsonNode value) {
        if (value==null || value.toString().length()>1048576) throw new BizException("返回值为空或过大");
        try { validate(schema,value,"result"); }
        catch (BizException e) { throw new BizException("服务返回与工具契约不符"); }
    }

    private static void validate(JsonNode s, JsonNode v, String path) {
        boolean valid = switch (s.path("type").asText()) {
            case "object" -> v.isObject();
            case "array" -> v.isArray();
            case "integer" -> v.isIntegralNumber();
            case "number" -> v.isNumber();
            case "string" -> v.isTextual();
            case "boolean" -> v.isBoolean();
            default -> v.isNull();
        };
        if (!valid) throw invalid(path);
        if (s.has("enum")) {
            boolean found = false;
            for (var item : s.get("enum")) if (item.equals(v)) found = true;
            if (!found) throw invalid(path);
        }
        if (v.isObject()) {
            for (var key : s.path("required")) if (!v.has(key.asText())) throw invalid(path + "." + key.asText());
            v.fields().forEachRemaining(f -> {
                JsonNode child = s.path("properties").get(f.getKey());
                if (child != null) validate(child, f.getValue(), path + "." + f.getKey());
                else if (!s.path("additionalProperties").asBoolean(false)) throw invalid(path + "." + f.getKey());
            });
        } else if (v.isArray()) {
            bounds(s, v.size(), "minItems", "maxItems", path);
            if (s.has("items")) for (var child : v) validate(s.get("items"), child, path + "[]");
        } else if (v.isTextual()) {
            bounds(s, v.textValue().codePointCount(0,v.textValue().length()), "minLength","maxLength", path);
        } else if (v.isNumber()) bounds(s, v.doubleValue(), "minimum", "maximum", path);
    }

    private static void bounds(JsonNode s, double value, String min, String max, String path) {
        if (s.has(min) && value < s.get(min).asDouble() || s.has(max) && value > s.get(max).asDouble()) throw invalid(path);
    }

    private static BizException invalid(String path) { return new BizException("请检查参数 " + path); }
}
