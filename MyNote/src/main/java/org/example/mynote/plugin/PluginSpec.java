package org.example.mynote.plugin;

import com.fasterxml.jackson.databind.JsonNode;
import org.example.mynote.common.BizException;
import java.util.*;
import java.util.regex.Pattern;

/** A definition contains only portable declarations. Grants, previews and values never belong here. */
public record PluginSpec(int version, List<Field> inputs, List<Field> outputs, Map<String,Ref> variables,
                         List<Step> steps, String original, String purpose) {
    public record Field(String key, String label, String type, String description, boolean open,
                        String source, boolean required, JsonNode initial) {
        public static Field text(String key,String label,boolean open) {
            return new Field(key,label,"text","",open,"text",true,null);
        }
        public void validate(JsonNode value) {
            boolean ok = value != null && switch (type) {
                case "text" -> value.isTextual() && value.textValue().length()<=100000 && (!required || !value.textValue().isBlank());
                case "number" -> value.isNumber() && Double.isFinite(value.asDouble());
                case "boolean" -> value.isBoolean();
                case "list" -> value.isArray() && value.size()<=2000 && value.toString().length()<=100000
                        && (!required || !value.isEmpty()) && java.util.stream.StreamSupport.stream(value.spliterator(),false).allMatch(JsonNode::isTextual);
                default -> false;
            };
            if (!ok) throw new BizException(label+" ("+key+") 缺失、过长或类型不符，需要 "+type);
        }
    }
    public record Target(String pluginId,String toolKey,int major,String name) {
        public void check() {
            if (pluginId==null || !pluginId.matches("[a-zA-Z0-9_-]{1,64}") || toolKey==null ||
                    !toolKey.matches("[a-zA-Z0-9_.-]{1,64}") || major<0 || name==null || name.length()>200)
                throw new BizException("请重新选择来源插件和版本");
        }
    }
    public record Ref(Target target,String outputKey,String label,String type) {}
    public record Step(String stepId,String op,String label,String arg,Target target,Map<String,String> bind) {
        public Step { bind=bind==null?Map.of():bind; }
    }
    public PluginSpec {
        inputs=inputs==null?List.of():inputs;
        outputs=outputs==null?List.of():outputs;
        variables=variables==null?Map.of():variables;
        steps=steps==null?List.of():steps;
    }
    public static final PluginSpec EMPTY = new PluginSpec(1,null,null,null,null,null,null);
    public static final String FLOW="#!xiaowo/flow-1";
    public static final Pattern TOKEN=Pattern.compile("\\{\\{(title|note|selection|selected|markdown|siblings|(?:var|input)\\.[\\w-]+)}}");
    public static final Set<String> NOTE=Set.of("selection","selected","note","title","markdown","siblings");
    public static final Set<String> TYPES=Set.of("text","number","list","boolean");
    static final Set<String> ARG=Set.of("keep","drop","starts","take","heading","prefix","ai");
    static final Set<String> LOCAL=Set.of("source","trim","unique","sort","reverse","number","preview","copy","insert");
    public static void checkPublic(String content) {
        if (Pattern.compile("(?i)open\\.feishu\\.cn/.*/hook/|https?://[^\\s/]+@|\\bsk-[a-z0-9_-]{12,}|bearer\\s+[a-z0-9_.-]{8,}|(?:api[_-]?key|password|token|secret|webhook)[\"']?\\s*[:=]\\s*[\"']?[^\\s{}\"']{4,}").matcher(content).find())
            throw new BizException("发布内容疑似包含凭据，请移除密钥或私人地址");
    }
    public static void key(String s) {
        if (s==null || !s.matches("[a-zA-Z][a-zA-Z0-9_-]{0,63}") ||
                s.matches("(?i)password|secret|api[_-]?key|token|authorization|confirmation|storage|endpoint|credential|constructor|prototype"))
            throw new BizException("字段标识无效或为保留字段");
    }
    public static void fields(List<Field> list,boolean input) {
        var keys=new HashSet<String>();
        if (list.size()>32) throw new BizException("最多 32 个字段");
        for (var f:list) {
            if (f==null || f.label==null || f.label.isBlank() || f.label.length()>80 || f.type==null || !TYPES.contains(f.type)
                    || f.description!=null && f.description.length()>500 || !keys.add(f.key))
                throw new BizException("请检查字段名、类型和重复标识");
            key(f.key);
            if (input && (f.open || f.source!=null || f.key.equals("selection"))) throw new BizException("输入不能作为开放结果");
            if (f.initial!=null && !f.initial.isNull()) {
                if (!input) throw new BizException("输出不能含样本");
                f.validate(f.initial);
            }
        }
    }
    public List<Field> open() { return outputs.stream().filter(Field::open).toList(); }
    public List<Target> targets() {
        var all=new ArrayList<Target>();
        variables.values().forEach(v->all.add(v.target));
        steps.forEach(s->{ if (s.target!=null) all.add(s.target); });
        return all;
    }
    public void check(String system,String template) {
        fields(inputs,true);
        fields(outputs,false);
        boolean flow=FLOW.equals(system);
        if (version!=1 || flow==steps.isEmpty() || steps.size()>25 || variables.size()>32 ||
                purpose!=null && purpose.length()>300) throw new BizException("流程版本或步骤数量无效");
        if (original!=null && Workflow.parse(original)==null) throw new BizException("旧版原文格式错误");
        if ((!variables.isEmpty() || steps.stream().anyMatch(s->s!=null && s.target!=null)) && !open().isEmpty()
                && (purpose==null || purpose.isBlank())) throw new BizException("请说明再次开放上游结果的来源和用途");
        var available=new HashSet<>(NOTE);
        for (var f:inputs) available.add("input."+f.key);
        variables.forEach((k,r)->{
            key(k);
            if (r==null || r.target==null || r.type==null || !TYPES.contains(r.type) || r.label==null || r.label.length()>80)
                throw new BizException("变量定义无效");
            r.target.check();
            key(r.outputKey);
            available.add("var."+k);
        });
        var ids=new HashSet<String>();
        int calls=0;
        var used=new HashSet<String>();
        if (!flow && template!=null) TOKEN.matcher(template).results().forEach(m->used.add(m.group(1)));
        for (var s:steps) {
            if (s==null || s.op==null || s.label!=null && s.label.length()>100 || s.bind.size()>32)
                throw new BizException("步骤格式无效");
            key(s.stepId);
            for (var entry:s.bind.entrySet()) {
                key(entry.getKey());
                String path=entry.getValue();
                if (path==null || !available.contains(path) && !prior(ids,path))
                    throw new BizException("步骤引用无效，请调整顺序或重新绑定输入");
                used.add(path);
            }
            if (!ids.add(s.stepId)) throw new BizException("步骤标识重复");
            if (s.op.equals("call")) {
                if (s.target==null) throw new BizException("请选择插件");
                s.target.check();
                calls++;
            } else {
                if (s.target!=null || !s.bind.keySet().equals(Set.of("text")) || !(LOCAL.contains(s.op)||ARG.contains(s.op)))
                    throw new BizException("请检查步骤及输入");
                if (s.op.equals("ai")) calls++;
            }
            if (ARG.contains(s.op) && (s.arg==null || s.arg.isBlank() || s.arg.length()>2000 ||
                    s.op.equals("take") && !s.arg.matches("[1-9][0-9]{0,3}"))) throw new BizException("步骤参数无效");
        }
        if (calls>8) throw new BizException("一次流程最多调用 8 次工具或模型");
        for (var path:used) if (!available.contains(path) && !prior(ids,path)) throw new BizException("未声明变量 "+path);
        for (var k:variables.keySet()) if (!used.contains("var."+k)) throw new BizException("请移除未使用的变量");
        for (var f:outputs) {
            if ("text".equals(f.source) && !"text".equals(f.type) || !"text".equals(f.source) && !prior(ids,f.source))
                throw new BizException("请选择明确的输出来源，纯文本只能整段开放");
        }
    }
    private static boolean prior(Set<String> ids,String path) {
        if (path==null) return false;
        var p=path.split("\\.",-1);
        return p.length==3 && p[0].equals("step") && ids.contains(p[1]) && p[2].matches("[a-zA-Z][a-zA-Z0-9_-]{0,63}");
    }
}
