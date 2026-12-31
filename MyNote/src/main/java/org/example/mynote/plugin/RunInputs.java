package org.example.mynote.plugin;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import org.example.mynote.common.BizException;
import org.example.mynote.entity.NoteDO;
import org.example.mynote.plugin.ext.Arguments;
import java.util.*;
import static org.example.mynote.plugin.PluginSpec.*;
import static org.example.mynote.plugin.ToolCatalog.*;

/** Request-local resolution. No network, plugin execution or grant changes here. */
final class RunInputs {
    record Prepared(Entry entry,String scope,Map<String,JsonNode> values,List<String> sources,JsonNode args) {}
    static final class Pause extends RuntimeException {
        final Map<String,Object> data;
        Pause(Map<String,Object> data) {this.data=data;}
    }
    final Index index;
    final NoteDO note;
    final AiToolRequest req;
    final AiToolContext ctx;
    final ObjectMapper json;
    final PluginStore db;
    final ToolCatalog catalog;
    final Set<PluginStore.Grant> grants;
    final String revision;
    final JsonNode params;
    private final Map<String,Prepared> prepared=new HashMap<>();
    RunInputs(AiToolContext ctx,AiToolRequest req,ToolCatalog catalog,PluginStore db,ObjectMapper json) {
        this.ctx=ctx; this.req=req; this.catalog=catalog; this.db=db; this.json=json;
        note=ctx.requireNote(req.getNoteId());
        revision=ctx.materials()==null
                ? db.hash(note.getTitle(),note.getContent(),note.getNoteType(),note.getSummary(),Objects.toString(note.getUpdateTime(),""))
                : db.hash("selected",ctx.materials().notes());
        params=json.valueToTree(req.getParams());
        if (params.toString().length()>500000 || Objects.toString(req.getSelection(),"").length()>100000)
            throw new BizException("运行输入过长");
        if (params.hasNonNull("expected") && !revision.equals(params.path("expected").asText()))
            throw new BizException("笔记已更新，请重新运行");
        index=catalog.index(ctx.userId());
        grants=new HashSet<>(db.grants(ctx.userId()));
    }
    static String string(JsonNode n) {
        if (n==null || n.isNull()) throw new BizException("未绑定输入，请检查步骤和字段");
        if (!n.isArray()) return n.asText();
        var lines=new StringJoiner("\n");
        n.forEach(x->lines.add(x.asText()));
        return lines.toString();
    }
    private void checkGraph(Entry e,Set<String> stack,Set<String> done) {
        if (done.contains(e.info().runtime())) return;
        if (stack.size()>=16 || !stack.add(e.info().runtime())) throw new BizException("检测到插件循环引用或依赖过深");
        for (var t:e.spec().targets()) checkGraph(index.require(t),stack,done);
        stack.remove(e.info().runtime());
        done.add(e.info().runtime());
    }
    Prepared prepare(String id) {
        var root=index.runtime(id);
        if (params.hasNonNull("until")) {
            var s=root.spec();
            int end=0;
            for (var step:s.steps()) {
                end++;
                if (step.stepId().equals(params.path("until").asText())) break;
            }
            if (end==0 || !s.steps().get(end-1).stepId().equals(params.path("until").asText()))
                throw new BizException("请重新选择试运行步骤");
            var steps=s.steps().subList(0,end);
            var vars=new LinkedHashMap<String,Ref>();
            var inputs=new ArrayList<Field>();
            for (var step:steps) for (var path:step.bind().values()) {
                if (path.startsWith("var.")) vars.put(path.substring(4),s.variables().get(path.substring(4)));
                if (path.startsWith("input.")) for (var f:s.inputs()) if (path.equals("input."+f.key())&&!inputs.contains(f)) inputs.add(f);
            }
            var partial=new PluginSpec(1,inputs,List.of(),vars,steps,null,null);
            var t=root.info();
            var subset=new Tool(t.runtime(),t.target(),t.author(),t.kind(),t.version(),t.enabled(),t.connected(),
                    steps.stream().anyMatch(x->x.op().equals("ai")),false,access(root.local(),partial),inputs,List.of(),t.revision());
            root=new Entry(subset,root.local(),partial,null);
        }
        checkGraph(root,new HashSet<>(),new HashSet<>());
        return resolve(root,true);
    }
    static String scopeKey(Tool t) {return t.target().pluginId()+":"+t.target().toolKey();}
    /** Validate the complete data flow before the first model or service call. */
    private void validateSteps(Entry e) {
        var known=new HashMap<String,String>();
        NOTE.forEach(k->known.put(k,"text"));
        e.spec().inputs().forEach(f->known.put("input."+f.key(),f.type()));
        e.spec().variables().forEach((k,v)->known.put("var."+k,v.type()));
        for (var s:e.spec().steps()) {
            String prefix="step."+s.stepId()+".";
            if (s.target()==null) {
                if (!"text".equals(known.get(s.bind().get("text")))) throw new BizException("步骤需要文本，请检查输入来源");
            } else {
                var child=index.require(s.target());
                if (child.info().kind().equals("prompt")&&!child.spec().variables().isEmpty())
                    throw new BizException("请选择仅处理绑定参数的提示词");
                for (var k:s.bind().keySet()) if (child.info().inputs().stream().noneMatch(f->f.key().equals(k)))
                    throw new BizException("工具没有此参数："+k);
                for (var f:child.info().inputs()) {
                    if (!s.bind().containsKey(f.key())&&!f.required()) continue;
                    if (!f.type().equals(known.get(s.bind().get(f.key()))))
                        throw new BizException("请检查「"+child.info().target().name()+"」的输入 "+f.label()+" 及类型");
                }
                child.info().outputs().forEach(f->known.put(prefix+f.key(),f.type()));
            }
            known.putIfAbsent(prefix+"text","text");
        }
        for (var f:e.spec().outputs()) if (!"text".equals(f.source())&&!f.type().equals(known.get(f.source())))
            throw new BizException("请重新绑定输出 "+f.label());
    }
    private Prepared resolve(Entry e,boolean root) {
        validateSteps(e);
        var t=e.info();
        if (prepared.containsKey(t.runtime())) return prepared.get(t.runtime());
        var values=new LinkedHashMap<String,JsonNode>();
        var stamps=new ArrayList<Object>();
        var sources=new ArrayList<String>();
        long user=ctx.userId();
        stamps.add(revision);
        stamps.add(t.revision());
        boolean model=t.model();
        boolean selection=t.access().stream().anyMatch(Set.of("selection","selected","selection.read","tasks","outline","knowledge","选区或正文")::contains);
        for (var step:e.spec().steps()) if (step.target()!=null) {
            var child=index.require(step.target()).info();
            if (!child.callable()) throw new BizException("此工具需要额外上下文，请使用仅接收绑定参数的插件");
            if (child.outbound() && step!=e.spec().steps().get(e.spec().steps().size()-1))
                throw new BizException("外发操作只能作为最后一步");
            if ("picker".equals(child.kind())) {
                if (!root || !t.outputs().isEmpty() || e.spec().steps().stream().anyMatch(s->s.op().equals("ai") ||
                        s.target()!=null && !index.require(s.target()).info().kind().equals("picker")))
                    throw new BizException("外部文字只允许在本次工作流中整理，不能发送给模型、其他插件或开放为变量");
                var pick=params.path("picks").path(step.stepId());
                if (!pick.isTextual()) throw new Pause(Map.of("action","pick","runtime",child.runtime(),
                        "consumer",t.target().pluginId(),"step",step.stepId(),"expected",revision,
                        "message","选择文字供「"+t.target().name()+"」本次整理"));
                catalog.platform.selected(pick.asText(),child.runtime(),t.target().pluginId(),step.stepId(),false);
                stamps.add(pick.asText());
            }
            stamps.add(child.revision());
            model|=child.model();
            selection|=child.access().contains("选区或正文");
        }
        if (model) {
            var m=ctx.currentRuntime();
            if (m!=null) stamps.add(db.hash(m.getProviderName(),m.getBaseUrl(),m.getModelName(),m.getTemperature(),m.getMaxTokens()));
        }
        if (selection) stamps.add(Objects.toString(req.getSelection(),""));
        var access=t.access();
        if (access.contains("note")||access.contains("siblings")) {
            var context=ctx.buildContext(req.getNoteId(),access.contains("siblings"));
            if (access.contains("note")) values.put("note",TextNode.valueOf(context.getNoteBlock()));
            if (access.contains("siblings")) values.put("siblings",TextNode.valueOf(context.getSiblingBlock()));
        }
        for (String key:access) if (NOTE.contains(key)&&!values.containsKey(key)) {
            var value=switch(key) {
                case "title" -> note.getTitle();
                case "markdown" -> note.getContent();
                default -> req.getSelection();
            };
            if ((key.equals("selected") || key.equals("selection") && t.kind().equals("flow")) && (value==null || value.isBlank()) && root)
                throw new BizException("请先选中摘录，不会自动读取全文");
            values.put(key,TextNode.valueOf(Objects.toString(value,"")));
        }
        stamps.add(db.hash(values));
        var args=root?params.path("args"):params.path("scopes").path(scopeKey(t));
        var inputs=e.schema()==null?e.spec().inputs():t.inputs().stream().filter(f->!e.spec().variables().containsKey(f.key())).toList();
        if (!root && !inputs.isEmpty() && !args.isObject())
            throw new Pause(Map.of("action","inputs","runtime",t.runtime(),"scopeKey",scopeKey(t),"inputs",inputs,"expected",revision,
                    "message","请核对「"+t.target().name()+"」的处理条件"));
        if (args.isMissingNode() || args.isNull()) args=json.createObjectNode();
        if (!args.isObject()) throw new BizException("请检查输入");
        if (root && ctx.materials()!=null && params.hasNonNull("contextField")) {
            String name=params.get("contextField").asText();
            var schema=e.schema()==null?null:e.schema().path("properties").path(name);
            if (schema==null || !"string".equals(schema.path("type").asText()) || schema.has("enum")
                    || args.has(name) || e.spec().variables().containsKey(name))
                throw new BizException("请选择一个未绑定的文本参数作为笔记输入");
            int limit=Math.min(48000, schema.path("maxLength").asInt(48000));
            args=((ObjectNode)args.deepCopy()).put(name,ctx.trackExcerpt(ctx.materials().render(limit,false)));
        }
        if (e.schema()==null) for (var f:inputs) {
            var value=args.has(f.key())?args.get(f.key()):f.initial();
            if ((value==null||value.isNull()) && !f.required()) value=TextNode.valueOf("");
            else f.validate(value);
            values.put("input."+f.key(),value);
            stamps.add(value);
        }
        for (var binding:e.spec().variables().entrySet()) {
            var ref=binding.getValue();
            var grant=catalog.permission(index,index.runtime(t.runtime()),ref);
            var source=index.require(ref.target());
            var field=source.info().field(ref.outputKey());
            String label=source.info().target().name()+" · "+field.label();
            if (!grants.contains(grant)) throw new Pause(Map.of("action","grant","grant",grant,"expected",revision,
                    "message","「"+t.target().name()+"」申请读取「"+label+"」（"+source.info().author()+"）\n"+disclosure(index,index.runtime(t.runtime()))));
            var prior=resolve(source,false);
            var saved=db.read(user,req.getNoteId(),ref.target(),field.key(),prior.scope()).orElseThrow(()->{
                var stale=db.exists(user,req.getNoteId(),ref.target(),field.key());
                return new Pause(Map.of("action","refresh","expected",revision,"runtime",source.info().runtime(),
                        "scopeKey",scopeKey(source.info()),"name",source.info().target().name(),
                        "message",(stale?"笔记或处理条件已更新":"这篇笔记还没有"+field.label())+"，请运行「"+source.info().target().name()+"」\n"+disclosure(index,source)));
            });
            field.validate(saved.value());
            values.put("var."+binding.getKey(),saved.value());
            sources.add(label+" · "+saved.time());
            stamps.add(saved.run());
        }
        if (e.schema()!=null) {
            ObjectNode resolved=args.deepCopy();
            for (var key:e.spec().variables().keySet()) {
                if (resolved.has(key)) throw new BizException("已绑定的参数不可覆盖："+key);
                resolved.set(key,values.get("var."+key));
            }
            Arguments.validate(e.schema(),resolved);
            args=resolved;
            stamps.add(json.convertValue(args,TreeMap.class));
        }
        if (ctx.materials()!=null && t.kind().equals("prompt")) fitPrompt(template(e.local()),values);
        var result=new Prepared(e,db.hash(stamps),values,sources,args);
        prepared.put(t.runtime(),result);
        return result;
    }

    // 旧模板可同时引用正文和选区。先预留固定文本、普通参数和摘要，再给每次全文引用均分余量。
    private void fitPrompt(String template,Map<String,JsonNode> values) {
        var raw=Set.of("selection","selected","markdown");
        int remaining=100000-template.length(), copies=0;
        var tokens=TOKEN.matcher(template);
        while (tokens.find()) {
            remaining+=tokens.group().length();
            String key=tokens.group(1);
            if (raw.contains(key)) copies++;
            else remaining-=string(values.get(key)).length();
        }
        if (copies==0 || note.getContent().length()<=remaining/copies) return;
        var excerpt=TextNode.valueOf(ctx.trackExcerpt(ctx.materials().render(remaining/copies,false)));
        raw.forEach(key->values.replace(key,excerpt));
    }
}
