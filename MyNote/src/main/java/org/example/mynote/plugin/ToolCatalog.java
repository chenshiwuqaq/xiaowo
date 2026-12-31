package org.example.mynote.plugin;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.example.mynote.common.BizException;
import org.example.mynote.dao.*;
import org.example.mynote.entity.AiToolDO;
import org.example.mynote.plugin.ext.*;
import org.springframework.stereotype.Service;
import java.util.*;

import static org.example.mynote.plugin.PluginSpec.*;

@Service
@RequiredArgsConstructor
public class ToolCatalog {
    private final PluginStore store;
    final PlatformAccess platform;
    private final ExtensionStore extensions;
    private final AiToolDAO users;
    private final MarketPluginDAO market;
    private final List<AiToolPlugin> builtins;

    public record Tool(String runtime,Target target,String author,String kind,String version,boolean enabled,boolean connected,
                       boolean model,boolean outbound,Set<String> access,List<Field> inputs,List<Field> outputs,String revision) {
        public Field field(String key) {
            return outputs.stream().filter(f->f.key().equals(key)&&f.open()).findFirst()
                    .orElseThrow(()->new BizException(target.name()+" 已取消开放该字段，请更换变量"));
        }
        public boolean callable() {
            return !Set.of("flow","legacy").contains(kind) && !(kind.equals("js") &&
                    (access.contains("note.read")||access.contains("selection.read")||access.contains("storage"))) &&
                    !(kind.equals("prompt") && access.stream().anyMatch(a->!Set.of("selected","selection").contains(a)));
        }
    }
    public record Entry(Tool info,AiToolDO local,PluginSpec spec,JsonNode schema) {}
    public record Index(Map<String,Entry> entries) {
        public Entry runtime(String id) {
            var e=entries.get(id);
            if (e==null) throw new BizException("找不到插件，请检查是否已安装");
            if (!e.info.enabled) throw new BizException("请先启用「"+e.info.target.name()+"」");
            if (!e.info.connected) throw new BizException("请先在服务连接中绑定「"+e.info.target.name()+"」");
            return e;
        }
        public Entry require(Target t) {
            for (var e:entries.values()) {
                var actual=e.info.target;
                if (actual.pluginId().equals(t.pluginId()) && actual.toolKey().equals(t.toolKey())) {
                    if (actual.major()!=t.major()) throw new BizException(t.name()+" 版本不兼容，请重新选择");
                    return runtime(e.info.runtime);
                }
            }
            throw new BizException("请安装「"+t.name()+"」或更换引用");
        }
        public List<String> affected(String pluginId) {
            var seen=new HashSet<String>();
            var result=new LinkedHashSet<String>();
            seen.add(pluginId);
            boolean changed;
            do {
                changed=false;
                for (var e:entries.values()) if (e.spec.targets().stream().anyMatch(t->seen.contains(t.pluginId()))
                        && seen.add(e.info.target.pluginId())) {
                    changed=true;
                    result.add(e.info.target.name());
                }
            } while (changed);
            return List.copyOf(result);
        }
    }
    public static String template(AiToolDO local) {
        var t=local.getUserTemplate();
        return t==null || t.isBlank()?"{{note}}{{selection}}":t;
    }
    public static Set<String> access(AiToolDO local,PluginSpec spec) {
        var paths=new TreeSet<String>();
        var old=Workflow.parse(local.getSystemPrompt());
        if (old!=null) paths.add(old.source());
        else if (!spec.steps().isEmpty()) spec.steps().forEach(s->paths.addAll(s.bind().values()));
        else TOKEN.matcher(template(local)).results().forEach(m->paths.add(m.group(1)));
        paths.retainAll(NOTE);
        if (old!=null) paths.add(old.source());
        return paths;
    }
    private static List<Field> inputs(JsonNode schema) {
        var fields=new ArrayList<Field>();
        var required=new HashSet<String>();
        schema.path("required").forEach(n->required.add(n.asText()));
        schema.path("properties").fields().forEachRemaining(e->{
            var v=e.getValue();
            fields.add(new Field(e.getKey(),v.path("title").asText(e.getKey()),Manifest.type(v),
                    v.path("description").asText(""),false,null,required.contains(e.getKey()),null));
        });
        return fields;
    }
    public Index index(long user) {
        var all=new LinkedHashMap<String,Entry>();
        for (var p:builtins) {
            if (p instanceof org.example.mynote.plugin.builtin.DeliveryPlugin) {
                var t=new Tool(p.id(),new Target("builtin-delivery","main",1,p.name()),"栖迟","builtin","1",true,true,
                        false,true,Set.of("仅绑定的文本"),List.of(Field.text("text","消息正文",false)),List.of(),"1");
                all.put(t.runtime,new Entry(t,null,EMPTY,null));
                continue;
            }
            boolean ref=p.id().equals("references");
            var fields=ref||p.id().equals("knowledge")
                    ?List.of(new Field("titles","标题列表","list","只包含标题",true,"titles",false,null))
                    :List.of(Field.text("text",p.name(),true));
            var t=new Tool(p.id(),new Target("builtin-"+p.id(),"main",1,p.name()),"栖迟","builtin","1",true,true,
                    ref||p.requiresModel(),false,ref?Set.of("markdown","联网检索"):Set.of("选区或正文"),List.of(),fields,p.id());
            all.put(t.runtime,new Entry(t,null,EMPTY,null));
        }
        for (var local:users.findByUserIdOrderBySortOrderAscIdAsc(user)) {
            var d=store.get("T",user,local.getId());
            var spec=d.spec();
            var legacy=Workflow.parse(local.getSystemPrompt());
            var kind=legacy!=null?"legacy":spec.steps().isEmpty()?"prompt":"flow";
            var access=access(local,spec);
            var args=new ArrayList<>(spec.inputs());
            if (kind.equals("prompt") && (access.contains("selection")||access.contains("selected")))
                args.add(new Field("selection","传给提示词的选区","text","",false,null,true,null));
            var author=d.marketId()==null?"我":market.findById(d.marketId()).map(p->p.getAuthorName()+" #"+p.getAuthorId()).orElse("已下架");
            var signature=store.hash(local.getId(),local.getSystemPrompt(),local.getUserTemplate(),spec.inputs(),spec.steps(),
                    spec.variables().entrySet().stream().map(e->List.of(e.getKey(),e.getValue().target().pluginId(),
                            e.getValue().target().toolKey(),e.getValue().outputKey())).toList(),
                    spec.outputs().stream().map(f->List.of(f.key(),f.type(),f.source(),f.open())).toList());
            var t=new Tool("user:"+local.getToolId(),new Target(d.pluginId(),"main",1,local.getName()),author,kind,"1",
                    Boolean.TRUE.equals(local.getEnabled()),true,legacy!=null?legacy.model()||legacy.source().equals("references"):
                    kind.equals("prompt")||spec.steps().stream().anyMatch(s->s.op().equals("ai")),legacy!=null&&legacy.outbound(),
                    access,args,spec.open(),signature);
            all.put(t.runtime,new Entry(t,local,spec,null));
        }
        for (var r:extensions.catalog(user)) {
            if (!r.installed()) continue;
            var m=r.manifest();
            if (m.v2()) {
                if (!extensions.available(user,m)) continue;
                for (var entry:m.platform().entries()) if (entry.surface().equals("workflow")) {
                    var key=new Target(r.pluginId(),"pick-"+entry.page(),Integer.parseInt(m.version().split("[.]")[0]),
                            m.name()+" · 选择文字");
                    var picker=new Tool("pick:"+r.id()+":"+entry.page(),key,r.authorName(),"picker",m.version(),
                            r.enabled(),true,false,false,Set.of("手动选择文字，仅供本次工作流整理"),List.of(),List.of(),m.platform().digest());
                    all.put(picker.runtime,new Entry(picker,null,EMPTY,null));
                }
            }
            for (var tool:m.tools()) {
                if (!m.workflow(tool.name())) continue;
                var key=new Target(r.pluginId(),tool.name(),Integer.parseInt(m.version().split("\\.")[0]),m.name()+" · "+tool.name());
                var personal=store.arguments(user,key);
                var t=new Tool("ext:"+r.id()+":"+tool.name(),key,r.authorName()+" #"+r.authorId(),m.runtime(),m.version(),
                        r.enabled(),!"mcp".equals(m.runtime())||r.connectionId()!=null,false,m.allows("network"),
                        m.permissions(),inputs(tool.inputSchema()),tool.outputs().stream().filter(Field::open).toList(),
                        store.hash(r.id(),r.connectionId(),m.version(),personal));
                all.put(t.runtime,new Entry(t,null,personal,tool.inputSchema()));
            }
        }
        return new Index(all);
    }
    public static String disclosure(Index index,Entry e) {
        var names=new LinkedHashSet<String>();
        var tools=new ArrayList<Tool>();
        tools.add(e.info);
        for (var s:e.spec.steps()) if (s.target()!=null) tools.add(index.require(s.target()).info);
        for (var t:tools) {
            for (var access:t.access) names.add(switch(access) {
                case "note" -> "笔记上下文（去格式，长文截断）";
                case "title" -> "当前标题";
                case "selection","selected","selection.read" -> "选区";
                case "markdown","note.read" -> "原始正文";
                case "siblings" -> "同目录其他笔记摘要";
                case "network" -> "联网确认";
                case "storage" -> "插件私有存储";
                case "ui" -> "表格展示";
                default -> access;
            });
            if (t.model) names.add("发送给个人模型");
            if (t.outbound) names.add("外部服务 · "+t.target.name());
        }
        if (!e.info.outputs.isEmpty()) names.add("可再次开放 "+e.info.outputs.stream().map(Field::label).toList()+" "+Objects.toString(e.spec.purpose(),""));
        return String.join(" · ",names);
    }
    public PluginStore.Grant permission(Index index,Entry e,Ref ref) {
        var source=index.require(ref.target()).info;
        var f=source.field(ref.outputKey());
        if (!f.type().equals(ref.type())) throw new BizException("变量类型已变化，请重新绑定 "+f.label());
        return new PluginStore.Grant(e.info.target.pluginId(),source.target.pluginId(),source.target.toolKey(),f.key(),
                store.hash(e.info.revision,disclosure(index,e),source.target.major(),f.type(),f.source(),new TreeSet<>(source.access),source.model,source.outbound));
    }
}
