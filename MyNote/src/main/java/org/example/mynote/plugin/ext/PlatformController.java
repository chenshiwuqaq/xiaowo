package org.example.mynote.plugin.ext;

import com.fasterxml.jackson.databind.*;
import jakarta.servlet.http.*;
import lombok.RequiredArgsConstructor;
import org.example.mynote.common.*;
import org.example.mynote.dto.*;
import org.example.mynote.plugin.PluginStore;
import org.example.mynote.service.NoteService;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.*;
import java.util.concurrent.*;
import static org.example.mynote.plugin.ext.V2Package.require;

@RestController
@RequestMapping("/api/extensions/{id}/platform")
@RequiredArgsConstructor
public class PlatformController {
    private final ExtensionStore store;
    private final PluginStore plugins;
    private final PluginAccounts accounts;
    private final PluginMemory memory;
    private final NoteService notes;
    private final PlatformStorage storage;
    private final ServiceRegistry registry;
    private final ObjectMapper json;
    private final JsRunner js;
    private final PlatformAccess access;
    private final Semaphore capacity=new Semaphore(16);
    private final Map<Long,Integer> calls=new ConcurrentHashMap<>();
    record Status(String revision,String grantedAt,boolean documents,Map<String,PluginAccounts.State> connections,
                  Map<String,PluginMemory.View> remembered,long serverTime) {}
    public static class Connection {
        public String revision,binding,action,account,secret;
        public UUID id;
        public boolean remember;
    }
    record Call(String revision,String tool,UUID account,JsonNode args,boolean confirmed) {}
    record Document(String revision,String page,String format,byte[] bytes,boolean confirmed) {}
    record Write(String revision,String action,UUID account,UUID operation,String source,String title,String content,
                 Long folderId,Long target,String baseRev,boolean another) {}
    record Saved(long noteId,boolean duplicate) {}

    @ModelAttribute
    public void headers(HttpServletResponse response) {response.setHeader("Cache-Control","private, no-store");}

    private PlatformAccess.Host current(long id,String revision){return access.current(id,revision);}
    record Pick(String revision,String page,UUID account,String consumer,String step,String text) {}
    @PostMapping("/pick")
    public Result<UUID> pick(@PathVariable long id,@RequestBody Pick p) {
        return limit(id,"pick",()->Result.ok(access.select(id,p.revision,p.page,p.account,p.consumer,p.step,p.text)));
    }
    @GetMapping
    public Result<Status> status(@PathVariable long id) {
        var host=access.host(id,null,false);
        var result=new HashMap<String,PluginAccounts.State>();
        var remembered=new HashMap<String,PluginMemory.View>();
        host.plan().services().keySet().forEach(key->{
            var scope=host.scope(key);
            result.put(key,accounts.state(scope));
            var view=memory.view(scope);
            if(view!=null)remembered.put(key,view);
        });
        return Result.ok(new Status(host.revision(),host.grantedAt(),registry.documents(),result,remembered,System.currentTimeMillis()));
    }
    private <T> T limit(long id,String op,java.util.function.Supplier<T> work) {
        long user=UserContext.require();
        if (!capacity.tryAcquire()) throw new BizException("插件服务繁忙，请稍后重试");
        long started=System.nanoTime();
        String status="error";
        try {
            require(calls.merge(user,1,Integer::sum)<=3,"并发请求过多，请稍后重试");
            T value=work.get();
            status="success";
            return value;
        } finally {
            calls.computeIfPresent(user,(k,v)->v==1?null:v-1);
            capacity.release();
            String trace=UUID.randomUUID().toString().substring(0,8);
            store.log(user,"v2:"+id+":"+op+" #"+trace+" "+(System.nanoTime()-started)/1000000+"ms",status);
        }
    }
    @PostMapping("/connection")
    public Result<?> connection(@PathVariable long id,@RequestBody Connection data) {
        var h=current(id,data.revision);
        require(data.binding!=null && data.action!=null,"请选择连接");
        var scope=h.scope(data.binding);
        if (data.action.equals("poll")) {
            boolean ready=accounts.finish(scope,data.id);
            if (ready) checkConnected(id,data.revision,scope);
            return Result.ok(ready);
        }
        require(Set.of("connect","resume","forget","switch","disconnect","authorize","settings").contains(data.action),"不支持此操作");
        return limit(id,data.action,()->{
            switch (data.action) {
                case "connect" -> {
                    if(data.remember)memory.connect(id,scope,data.id,data.account,data.secret,false);
                    else accounts.connect(scope,data.account,data.secret);
                }
                case "resume" -> memory.connect(id,scope,data.id,null,null,true);
                case "forget" -> memory.forget(id,scope,data.id);
                case "switch" -> accounts.select(scope,data.id);
                case "disconnect" -> accounts.disconnect(scope,data.id);
                default -> {return Result.ok(accounts.begin(scope,data.action.equals("settings")));}
            }
            checkConnected(id,data.revision,scope);
            return Result.ok();
        });
    }
    private void checkConnected(long id,String revision,PluginAccounts.Scope scope) {
        try { current(id,revision); }
        catch (BizException e) {
            var active=accounts.state(scope).current();
            if (active!=null) accounts.disconnect(scope,active);
            throw e;
        }
    }
    static JsonNode local(ExtensionStore.Installed item,Manifest.Tool tool,JsonNode args,JsRunner js,ObjectMapper json) {
        Arguments.validate(tool.inputSchema(),args);
        try {
            var input=json.createObjectNode().put("tool",tool.name());
            input.set("args",args);
            var output=js.run(json.readTree(item.source()).path("index.js").asText(),input);
            require(!output.has("request") && !output.has("storage") && !output.has("ui"),"V2 本地工具只能返回数据");
            var result=output.has("outputs")?output.get("outputs"):json.createObjectNode().put("text",output.path("text").asText());
            Arguments.result(tool.outputSchema(),result);
            return result;
        } catch (java.io.IOException ex) {throw new BizException("无法读取插件");}
    }
    @PostMapping("/call")
    public Result<JsonNode> call(@PathVariable long id,@RequestBody Call req) {
        var h=current(id,req.revision);
        var binding=h.tool(req.tool);
        var schema=h.m().tools().stream().filter(t->t.name().equals(req.tool)).findFirst().orElseThrow(ExtensionStore::missing);
        Arguments.validate(schema.inputSchema(),req.args);
        return limit(id,binding.id(),()->{
            JsonNode result;
            if (binding.connection()==null) result=local(h.item(),schema,req.args,js,json);
            else {
                require(req.confirmed || h.plan().pages().values().stream().anyMatch(p->req.tool.equals(p.tool())
                        && Set.of("list","detail").contains(p.type())),"请先确认发送字段与接收方");
                result=accounts.call(h.scope(binding.connection()),req.account,req.tool,req.args);
            }
            Arguments.result(schema.outputSchema(),result);
            current(id,req.revision);
            return Result.ok(result);
        });
    }
    @PostMapping("/parse")
    public Result<String> parse(@PathVariable long id,@RequestBody Document doc) {
        var h=current(id,doc.revision);
        var page=h.plan().pages().get(doc.page);
        require(registry.documents() && h.m().allows("files.parse") && doc.confirmed && page!=null &&
                "files".equals(page.type()) && page.documents()!=null && page.documents().contains(doc.format)
                && doc.bytes!=null && doc.bytes.length<=4*1024*1024,"未获授权、文档格式不支持或超过 4 MiB");
        return limit(id,"parse",()->{
            var text=PrivateDocuments.extract(doc.format,doc.bytes);
            current(id,doc.revision);
            return Result.ok(text);
        });
    }
    record Target(long id,String title,String revision) {}
    @GetMapping("/targets")
    public Result<List<Target>> targets(@PathVariable long id) {
        var h=access.host(id,null,false);
        require(h.m().allows("notes.append"),"未授权追加");
        return Result.ok(notes.list(null,null,null).stream().map(n->new Target(n.getId(),n.getTitle(),n.getRevision())).toList());
    }

    @PostMapping("/save")
    @Transactional
    public Result<Saved> save(@PathVariable long id,@RequestBody Write w) {
        require(w.revision!=null && w.operation!=null && w.source!=null && w.source.length()<=256 && w.title!=null &&
                w.title.length()<=200 && w.content!=null && !w.content.isBlank() && w.content.length()<=524288
                && w.folderId!=null && w.folderId>=0,"请检查标题、正文、目录或操作编号");
        var h=access.host(id,w.revision,true);
        var action=h.plan().actions().stream().filter(a->a.id().equals(w.action)).findFirst().orElseThrow(ExtensionStore::missing);
        boolean create=w.target==null;
        require(action.type().equals(create?"notes.previewCreate":"notes.previewAppend")
                && h.m().allows(create?"notes.create":"notes.append"),"此动作未授权");
        String account="";
        if (h.plan().tools().stream().anyMatch(t->t.id().equals(action.from()))) {
            var binding=h.tool(action.from()).connection();
            if (binding!=null) account=accounts.source(h.scope(binding),w.account);
        }
        String source=plugins.hash(account,action.from(),w.source);
        String digest=plugins.hash(source,w.title,w.content,w.folderId,w.target,w.baseRev);
        long user=UserContext.require();
        var old=storage.receipt(user,h,w.operation);
        if (old.isPresent()) {
            require(old.get().digest().equals(digest),"操作内容已变化，请重新确认");
            return Result.ok(new Saved(old.get().note(),false));
        }
        if (!w.another) {
            var prior=storage.previous(user,h,source);
            if (prior.isPresent()) return Result.ok(new Saved(prior.get(),true));
        }
        long note;
        if (create) {
            var dto=new NoteSaveDTO();
            dto.setTitle(w.title);
            dto.setContent(w.content);
            dto.setFolderId(w.folderId);
            note=notes.create(dto).getId();
        } else {
            var original=notes.detail(w.target);
            if (w.baseRev==null || !w.baseRev.equals(original.getRevision())) throw new BizException(ResultCode.VERSION_CONFLICT);
            var dto=new NoteUpdateDTO();
            dto.setSnapshot(true);
            dto.setBaseRev(Long.valueOf(w.baseRev));
            dto.setTitle(original.getTitle());
            dto.setContent(Objects.toString(original.getContent(),"")+"\n\n"+w.content);
            note=notes.update(w.target,dto).getId();
        }
        storage.remember(user,h,w.operation,digest,source,note);
        store.log(UserContext.require(),"v2:"+id+":"+(create?"create":"append"),"success");
        return Result.ok(new Saved(note,false));
    }
}
