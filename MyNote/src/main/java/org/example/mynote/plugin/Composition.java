package org.example.mynote.plugin;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import lombok.RequiredArgsConstructor;
import org.example.mynote.common.*;
import org.example.mynote.plugin.ext.*;
import org.example.mynote.plugin.builtin.FeishuTool;
import org.springframework.stereotype.Service;
import java.time.Duration;
import java.util.*;
import static org.example.mynote.plugin.PluginSpec.*;
import static org.example.mynote.plugin.ToolCatalog.*;
import static org.example.mynote.plugin.RunInputs.*;

@Service
@RequiredArgsConstructor
public class Composition {
    private final ToolCatalog catalog;
    private final PluginStore store;
    private final ObjectMapper json;
    private final ExtensionRuntime extensions;
    private final FeishuTool sender;
    private final Map<Long,Pending> pending=new LinkedHashMap<>();
    private record Pending(String token,String signature,String runtime,Map<String,Object> args,Map<String,JsonNode> outputs,String approval,long expiry) {}

    public void describeExtensions(long user,List<org.example.mynote.vo.AiToolVO> tools) {
        var index=catalog.index(user);
        for (var vo:tools) {
            var entry=index.entries().get(vo.getId());
            if (entry==null || !entry.info().enabled() || !entry.info().connected()) vo.setAgentCallable(false);
            if (entry==null || entry.spec().variables().isEmpty()) continue;
            vo.setSpec(entry.spec());
            vo.setAgentCallable(false);
            var keys=entry.spec().variables().keySet();
            ObjectNode schema=vo.getInputSchema().deepCopy();
            if (schema.get("properties") instanceof ObjectNode props) props.remove(keys);
            if (schema.get("required") instanceof ArrayNode required)
                for (int i=required.size()-1;i>=0;i--) if (keys.contains(required.get(i).asText())) required.remove(i);
            vo.setInputSchema(schema);
        }
    }

    public void describe(long user,org.example.mynote.entity.AiToolDO tool,org.example.mynote.vo.AiToolVO vo) {
        var spec=store.get("T",user,tool.getId()).spec();
        vo.setSpec(spec);
        if (!spec.steps().isEmpty()) {
            vo.setRequiresModel(spec.steps().stream().anyMatch(s->s.op().equals("ai")));
            vo.setAgentCallable(false);
        }
    }

    public AiToolResult run(String id,AiToolContext ctx,AiToolRequest req,Map<String,AiToolPlugin> builtins) {
        var inputs=new RunInputs(ctx,req,catalog,store,json);
        try {
            var p=inputs.prepare(id);
            var e=p.entry();
            var t=e.info();
            var params=inputs.params;
            if (params.path("inspect").asBoolean()) {
                String text=t.kind().equals("prompt")?prompt(e,p.values()):"";
                return AiToolResult.of("inspect",Map.of("expected",inputs.revision,"scope",p.scope(),"text",text,
                        "access",disclosure(inputs.index,e),"sources",p.sources(),"system",t.kind().equals("prompt")?e.local().getSystemPrompt():""));
            }
            if (params.hasNonNull("scope") && !p.scope().equals(params.path("scope").asText()))
                throw new BizException("输入或处理条件已更新，请重新预览");
            long run=store.start(ctx.userId(),t.runtime());
            String status="error";
            try {
                var exec=new Execution(inputs,p,builtins);
                var result=exec.run();
                if (!result.getRenderType().equals("preview") && !t.outputs().isEmpty() && !params.hasNonNull("until")) {
                    var fields=project(t,result,exec.values);
                    ctx.recheck();
                    var current=new RunInputs(ctx,req,catalog,store,json).prepare(id);
                    if (!current.scope().equals(p.scope())) throw new BizException("处理条件已变化，结果未保存");
                    store.save(ctx.userId(),req.getNoteId(),t.target(),p.scope(),run,fields);
                }
                status=result.getRenderType().equals("preview")?"preview":"success";
                return result;
            } finally {store.end(run,status);}
        } catch (Pause pause) {return AiToolResult.of("required",pause.data);}
    }

    private String prompt(Entry e,Map<String,JsonNode> values) {
        String user=DeclarativeToolPlugin.render(template(e.local()),key->string(values.get(key)));
        return user.isBlank()?"请根据你的设定，对当前内容给出输出。":user;
    }

    private Map<String,JsonNode> project(Tool t,AiToolResult result,Map<String,JsonNode> values) {
        var out=new LinkedHashMap<String,JsonNode>();
        JsonNode data=json.valueToTree(result.getData());
        for (var f:t.outputs()) {
            JsonNode v;
            if (t.kind().equals("builtin") && f.key().equals("titles")) {
                var list=json.createArrayNode();
                for (var item:data.path(data.has("items")?"items":"cards"))
                    if (item.path("title").isTextual()) list.add(item.get("title"));
                v=list;
            } else if (Set.of("js","mcp","v2").contains(t.kind())) v=result.fields().get(f.key());
            else if ("text".equals(f.source())) v=data.get("text");
            else v=values.get(f.source());
            f.validate(v);
            if (v.isTextual()&&v.asText().isBlank()) throw new BizException(f.label()+" 为空，未保存结果");
            out.put(f.key(),v);
        }
        return out;
    }

    private final class Execution {
        final RunInputs in;
        final Prepared prepared;
        final Entry root;
        final AiToolContext ctx;
        final AiToolRequest req;
        final Map<String,AiToolPlugin> builtins;
        final Map<String,JsonNode> values;
        final long deadline=System.nanoTime()+Duration.ofSeconds(120).toNanos();
        Execution(RunInputs inputs,Prepared prepared,Map<String,AiToolPlugin> builtins) {
            in=inputs; this.prepared=prepared; root=prepared.entry(); ctx=in.ctx; req=in.req;
            this.builtins=builtins; values=new LinkedHashMap<>(prepared.values());
        }
        Duration remaining() {
            long n=deadline-System.nanoTime();
            if (n<=0) throw new BizException("流程超时，已停止执行");
            return Duration.ofNanos(n);
        }
        AiToolResult model(String system,String user,boolean insert) {
            var m=ctx.currentRuntime();
            if (m==null) throw new BizException(ResultCode.AI_NOT_CONFIGURED);
            String answer=ctx.openAiClient().chatOnce(m,List.of(new org.example.mynote.ai.OpenAiClient.Message("system",system),
                    new org.example.mynote.ai.OpenAiClient.Message("user",user)),remaining());
            return AiToolResult.text(answer,m.getModelName(),insert);
        }
        AiToolResult invoke(Entry e,AiToolRequest request) {
            return switch(e.info().kind()) {
                case "js","mcp","v2" -> extensions.run(e.info().runtime(),ctx,request,false);
                case "builtin" -> builtins.get(e.info().runtime()).run(ctx,request);
                case "legacy" -> Workflow.parse(e.local().getSystemPrompt()).execute(ctx,request,builtins,json,sender,Boolean.TRUE.equals(e.local().getInsertable()));
                case "prompt" -> model(e.local().getSystemPrompt(),prompt(e,values),Boolean.TRUE.equals(e.local().getInsertable()));
                default -> throw new BizException("暂不支持嵌套工作流");
            };
        }
        String signature() {
            return store.hash(root.info().runtime(),req.getNoteId(),prepared.scope(),req.getSelection(),in.params.path("args"),in.params.path("until"));
        }
        AiToolResult hold(AiToolResult result,Entry e,Map<String,Object> args,String previous) {
            var data=json.valueToTree(result.getData());
            var outputs=new LinkedHashMap<String,JsonNode>();
            for (var f:root.spec().open()) if (values.containsKey(f.source())) outputs.put(f.source(),values.get(f.source()));
            var next=new Pending(UUID.randomUUID().toString(),signature(),e.info().runtime(),args,outputs,data.path("confirmation").asText(),
                    System.currentTimeMillis()+120000);
            synchronized(pending) {
                pending.values().removeIf(p->p.expiry()<=System.currentTimeMillis());
                if (pending.size()>=128) pending.remove(pending.keySet().iterator().next());
                pending.put(ctx.userId(),next);
            }
            return AiToolResult.of("preview",Map.of("destination",data.path("destination").asText(),
                    "text",data.path("text").asText(),"confirmation",next.token(),"previous",previous));
        }
        AiToolResult resume() {
            Pending old;
            synchronized(pending) {
                old=pending.get(ctx.userId());
                if (old==null || !old.token.equals(in.params.path("confirmation").asText()) ||
                        old.expiry<=System.currentTimeMillis() || !old.signature.equals(signature()))
                    throw new BizException("预览已失效，请重新核对内容和目标");
                pending.remove(ctx.userId());
            }
            var child=in.index.runtime(old.runtime);
            var request=new AiToolRequest(req.getNoteId(),req.getSelection(),null,Map.of("args",old.args,"confirmation",old.approval));
            var result=invoke(child,request);
            values.putAll(old.outputs());
            var steps=root.spec().steps();
            var prefix="step."+steps.get(steps.size()-1).stepId()+".";
            JsonNode data=json.valueToTree(result.getData());
            values.put(prefix+"text",data.path("text"));
            project(child.info(),result,Map.of()).forEach((key,value)->values.put(prefix+key,value));
            return result;
        }
        AiToolResult run() {
            if (root.schema()!=null) {
                var params=new LinkedHashMap<>(req.getParams());
                params.put("args",json.convertValue(prepared.args(),Map.class));
                return invoke(root,new AiToolRequest(req.getNoteId(),req.getSelection(),req.getSessionId(),params));
            }
            if (!root.info().kind().equals("flow")) return invoke(root,req);
            if (in.params.hasNonNull("confirmation")) return resume();
            var until=in.params.path("until").asText("");
            if (!until.isEmpty() && root.spec().steps().stream().noneMatch(s->s.stepId().equals(until)))
                throw new BizException("未找到试运行步骤");
            String text="";
            var previews=new ArrayList<Map<String,String>>();
            String action="preview";
            for (var s:root.spec().steps()) {
                remaining();
                var args=new LinkedHashMap<String,Object>();
                s.bind().forEach((key,path)->{
                    var value=values.get(path);
                    if (value==null) throw new BizException("请检查步骤顺序与输出字段："+path);
                    args.put(key,json.convertValue(value,Object.class));
                });
                var fields=new LinkedHashMap<String,JsonNode>();
                if (s.target()!=null || s.op().equals("ai")) {
                    // Re-read installation, grants, upstream runs and note revision at each call boundary.
                    ctx.recheck();
                    if (!new RunInputs(ctx,req,catalog,store,json).prepare(root.info().runtime()).scope().equals(prepared.scope()))
                        throw new BizException("处理条件已变化，请重新预览");
                }
                if (s.target()!=null) {
                    var child=in.index.require(s.target());
                    var t=child.info();
                    for (var f:t.inputs()) {
                        if (f.required()&&!args.containsKey(f.key())) throw new BizException("请绑定 "+f.label());
                        if (args.containsKey(f.key())) f.validate(json.valueToTree(args.get(f.key())));
                    }
                    if (args.keySet().stream().anyMatch(k->t.inputs().stream().noneMatch(f->f.key().equals(k))))
                        throw new BizException("存在未声明的工具参数");
                    AiToolResult result;
                    if (t.kind().equals("picker")) {
                        String ticket=in.params.path("picks").path(s.stepId()).asText();
                        String picked=catalog.platform.selected(ticket,t.runtime(),root.info().target().pluginId(),s.stepId(),false);
                        result=AiToolResult.text(picked,"",true);
                    } else if (t.kind().equals("prompt")) {
                        if (!child.spec().variables().isEmpty()) throw new BizException("请使用只处理绑定输入的提示词");
                        var bound=new HashMap<String,JsonNode>();
                        args.forEach((k,v)->bound.put("input."+k,json.valueToTree(v)));
                        for (var key:t.access()) bound.put(key,json.valueToTree(args.get("selection")));
                        for(var f:child.spec().inputs()) bound.putIfAbsent("input."+f.key(),f.initial()!=null&&!f.initial().isNull()?f.initial():TextNode.valueOf(""));
                        var user=prompt(child,bound);
                        previews.add(Map.of("label","模型输入 · "+t.target().name(),"text",user));
                        result=model(child.local().getSystemPrompt(),user,false);
                    } else {
                        var request=new AiToolRequest(req.getNoteId(),req.getSelection(),null,Map.of("args",args));
                        result=invoke(child,request);
                    }
                    if ("preview".equals(result.getRenderType())) return hold(result,child,args,text);
                    remaining();
                    fields.putAll(project(t,result,Map.of()));
                    var data=json.valueToTree(result.getData());
                    text=data.path("text").asText("");
                    if (text.isBlank() && fields.containsKey("titles")) text=string(fields.get("titles"));
                    if (Set.of("tasks","outline").contains(t.runtime()) && !data.path("insertable").asBoolean())
                        throw new BizException("没有可处理的内容");
                } else {
                    if (!(args.get("text") instanceof String input)) throw new BizException("请绑定文本类型的输入");
                    text=LOCAL.contains(s.op()) && Set.of("source","preview","copy","insert").contains(s.op())
                            ?input:Workflow.transform(s.op(),s.arg(),input,ctx,remaining());
                    if (Set.of("copy","insert","preview").contains(s.op())) action=s.op();
                }
                if (text.isBlank() || text.length()>100000) throw new BizException("步骤结果为空或超过 100000 字");
                String prefix="step."+s.stepId()+".";
                values.put(prefix+"text",TextNode.valueOf(text));
                fields.forEach((k,v)->values.put(prefix+k,v));
                if (Set.of("preview","copy","insert").contains(s.op())) {
                    String label=switch(s.op()) { case "copy" -> "待复制内容"; case "insert" -> "待插入内容"; default -> "预览"; };
                    previews.add(Map.of("label",Objects.toString(s.label(),label),"text",text,"action",s.op()));
                }
                if (s.stepId().equals(until)) break;
            }
            remaining();
            for (var s:root.spec().steps()) if (s.target()!=null) {
                var t=in.index.require(s.target()).info();
                if (t.kind().equals("picker")) catalog.platform.selected(in.params.path("picks").path(s.stepId()).asText(),
                        t.runtime(),root.info().target().pluginId(),s.stepId(),true);
            }
            return AiToolResult.of("text",Map.of("text",text,"insertable",Boolean.TRUE.equals(root.local().getInsertable()),
                    "action",action,"previews",previews));
        }
    }
}
