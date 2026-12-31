package org.example.mynote.plugin.ext;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import org.example.mynote.common.BizException;
import org.example.mynote.plugin.PluginSpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** The wire format is never deserialized as a trusted execution plan. */
public final class V2Package {
    public record Entry(String surface,String page,String context) {}
    public record Action(String id,String type,String from) {}
    public record Connection(String id,String serviceId,String auth,int version) {}
    public record Tool(String id,String connection,String effect,String schema,boolean workflow) {}
    public record Page(String type,String title,String tool,String detail,String items,String key,String label,
                       String subtitle,String body,String argument,int pageSize,List<String> accept,List<String> documents) {}
    public record Schema(String description,JsonNode input,JsonNode output,List<PluginSpec.Field> outputs) {}
    record Descriptor(int schemaVersion,int minHostApi,String id,String name,String description,String version,
                      List<Entry> entries,Map<String,String> pages,List<Connection> connections,List<Tool> tools,
                      Set<String> permissions,Set<String> optionalPermissions,List<Action> actions) {}
    public record Plan(int schemaVersion,int minHostApi,List<Entry> entries,Map<String,Page> pages,
                       List<Connection> connections,List<Tool> tools,List<Action> actions,
                       Map<String,ServiceRegistry.Disclosure> services,String digest) {}
    private static final Set<String> BASE=Set.of("notes.create","notes.append","files.select","files.parse","workflow.select");
    private final ObjectReader reader;
    private final Map<String,String> files;
    private final Set<String> used=new HashSet<>();
    private final ServiceRegistry registry;

    V2Package(ObjectMapper json,Map<String,String> files,ServiceRegistry registry) {
        this.files=files;
        this.registry=registry;
        reader=json.reader().with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    }
    static String digest(String value) {
        try {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}
        catch (java.security.NoSuchAlgorithmException e) {throw new IllegalStateException(e);}
    }
    static void require(boolean ok,String message) { if (!ok) throw new BizException(message); }
    static boolean key(String name) {
        return name!=null && name.matches("[a-zA-Z][a-zA-Z0-9_-]{0,63}") && !Set.of("constructor","prototype").contains(name);
    }
    private <T> T read(String name,Class<T> type) throws IOException {
        require(name!=null && files.containsKey(name) && used.add(name),"资源缺失或重复引用");
        T value=reader.forType(type).readValue(files.get(name));
        require(value!=null,"清单资源不能为空");
        return value;
    }
    private static <T> List<T> list(List<T> items) {return items==null?List.of():List.copyOf(items);}
    Manifest compile() throws IOException {
        try {return compileChecked();}
        catch (NullPointerException | IllegalArgumentException e) {throw new BizException("V2 清单缺少字段或格式错误");}
    }
    private Manifest compileChecked() throws IOException {
        Descriptor d=read("manifest.json",Descriptor.class);
        require(d.schemaVersion==2 && d.minHostApi>0 && d.minHostApi<=2,"宿主仅支持 V2 / API 2");
        var permissions=new TreeSet<>(d.permissions);
        var available=new HashSet<>(BASE);
        var services=new TreeMap<String,ServiceRegistry.Disclosure>();
        for (var c:list(d.connections)) {
            require(key(c.id) && !services.containsKey(c.id),"连接 ID 重复或无效");
            var service=registry.resolve(c);
            services.put(c.id,service);
            available.addAll(service.scopes().values());
        }
        require(!permissions.contains("files.parse") || registry.documents(),"文档解析未启用");
        require(available.containsAll(permissions),"未知权限或未登记的服务范围");
        if (d.optionalPermissions!=null && d.optionalPermissions.contains("files.parse") && registry.documents())
            permissions.add("files.parse");
        var definitions=new LinkedHashMap<String,Manifest.Tool>();
        var scopes=new HashSet<String>();
        var workflow=new HashSet<String>();
        for (var t:list(d.tools)) {
            require(key(t.id) && !Set.of("health","connect","revoke").contains(t.id) && !definitions.containsKey(t.id) && definitions.size()<32 && "read".equals(t.effect)
                    && t.schema.startsWith("tools/"),"工具重复或不是只读工具");
            var s=read(t.schema,Schema.class);
            Arguments.checkSchema(s.input);
            Arguments.checkSchema(s.output);
            require(s.description!=null && s.description.length()<=1000,"请填写工具说明");
            var fields=list(s.outputs);
            PluginSpec.fields(fields,false);
            if (t.connection!=null) {
                var service=services.get(t.connection);
                require(service!=null && service.scopes().containsKey(t.id) && !t.workflow && fields.isEmpty(),"工具未登记或试图共享外部数据");
                scopes.add(service.scopes().get(t.id));
                registry.contract(service,t.id,s.input,s.output);
            } else {
                require(files.containsKey("index.js"),"无连接工具需要提供 index.js");
                used.add("index.js");
                require(t.workflow || fields.isEmpty(),"页面结果不可复用");
                if (t.workflow) workflow.add(t.id);
                for (var f:fields) require(f.open() && f.key().equals(f.source()) &&
                        f.type().equals(Manifest.type(s.output.path("properties").path(f.key()))),"开放字段与输出契约不符");
                if (t.workflow) require(fields.stream().anyMatch(f->f.key().equals("text") && "text".equals(f.type())),"工作流需要开放 text");
            }
            definitions.put(t.id,new Manifest.Tool(t.id,s.description,s.input,s.output,fields));
        }
        require(permissions.containsAll(scopes),"缺少工具所需权限");
        for (var c:services.keySet()) require(list(d.tools).stream().anyMatch(t->c.equals(t.connection)),"存在未使用的连接");
        var pages=new LinkedHashMap<String,Page>();
        if (d.pages!=null) for (var e:d.pages.entrySet()) {
            require(key(e.getKey()) && !definitions.containsKey(e.getKey()) && e.getValue().startsWith("pages/") && pages.size()<32,"页面路径或数量不合法");
            var page=read(e.getValue(),Page.class);
            require(page.title!=null && !page.title.isBlank() && page.title.length()<=100,"请填写页面标题");
            var tool=definitions.get(page.tool);
            switch (page.type) {
                case "files" -> {
                    require(permissions.contains("files.select") && page.tool==null && !list(page.accept).isEmpty()
                            && list(page.accept).stream().allMatch(x->x.matches("[a-z0-9]{1,12}"))
                            && Set.of("docx","pptx").containsAll(list(page.documents)),"检查文件格式及选择权限");
                }
                case "list","detail","form" -> {
                    require(tool!=null,"页面未绑定工具");
                    var props=tool.outputSchema().path("properties");
                    if ("list".equals(page.type)) {
                        var rows=props.path(page.items);
                        var columns=rows.path("items").path("properties");
                        require(key(page.items) && key(page.key) && key(page.label) && (page.subtitle==null || key(page.subtitle))
                                && "array".equals(rows.path("type").asText()) && columns.has(page.key) && columns.has(page.label)
                                && (page.subtitle==null || columns.has(page.subtitle)) && page.pageSize>0 && page.pageSize<=100
                                && tool.inputSchema().path("properties").has("page"),"列表映射与工具契约不符");
                    } else require(key(page.body) && "string".equals(props.path(page.body).path("type").asText()),"正文映射无效");
                }
                default -> throw new BizException("不支持此页面组件");
            }
            pages.put(e.getKey(),page);
        }
        for (var p:pages.values()) if ("list".equals(p.type)) {
            var detail=pages.get(p.detail);
            require(detail!=null && "detail".equals(detail.type) && key(detail.argument)
                    && definitions.get(detail.tool).inputSchema().path("properties").has(detail.argument)
                    && Objects.equals(connection(d,p.tool),connection(d,detail.tool)),"列表与详情必须属于同一连接");
        }
        require(new HashSet<>(list(d.entries)).size()==list(d.entries).size() && list(d.entries).size()<=64,"入口重复或过多");
        for (var entry:list(d.entries)) {
            require(switch(entry.surface) {
                case "workflow" -> "none".equals(entry.context) && permissions.contains("workflow.select") && entry.page.length()<=56;
                case "library" -> "none".equals(entry.context);
                case "toolbar" -> Set.of("note","multiple").contains(entry.context);
                case "selection" -> "selection".equals(entry.context);
                default -> false;
            } && pages.containsKey(entry.page) && !"detail".equals(pages.get(entry.page).type),"入口或上下文不合法");
        }
        require(!list(d.entries).isEmpty() || !workflow.isEmpty(),"缺少可执行入口");
        var ids=new HashSet<String>();
        for (var a:list(d.actions)) {
            require(key(a.id) && ids.add(a.id) && (definitions.containsKey(a.from) ||
                    pages.containsKey(a.from) && "files".equals(pages.get(a.from).type)) && switch (a.type) {
                case "notes.previewCreate" -> permissions.contains("notes.create");
                case "notes.previewAppend" -> permissions.contains("notes.append");
                default -> false;
            },"动作未授权或缺少来源");
        }
        require(used.equals(files.keySet()),"压缩包包含未声明的资源");
        var content=new StringBuilder();
        new TreeMap<>(files).forEach((path,data)->content.append(path).append(':').append(digest(data)));
        services.forEach((name,s)->content.append(name).append(s.fingerprint()));
        var plan=new Plan(2,d.minHostApi,list(d.entries),pages,list(d.connections),list(d.tools),list(d.actions),services,digest(content.toString()));
        var manifest=new Manifest(d.id,d.name,d.description,d.version,"v2",permissions,null,List.copyOf(definitions.values()),plan);
        manifest.metadata();
        return manifest;
    }
    private static String connection(Descriptor d,String tool) {
        return d.tools.stream().filter(t->t.id.equals(tool)).findFirst().orElseThrow().connection;
    }
}
