package org.example.mynote.plugin.ext;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.example.mynote.common.BizException;
import org.example.mynote.plugin.*;
import org.example.mynote.vo.AiToolVO;
import org.springframework.stereotype.Service;
import java.util.*;

@Service
@RequiredArgsConstructor
public class ExtensionRuntime {
    private final ExtensionStore store;
    private final ObjectMapper json;
    private final RemoteTools remote;
    private final JsRunner js;
    private final Map<Long,Approval> approvals = new LinkedHashMap<>();

    private record Approval(String token, String tool, Long note, String destination,
                            String preview, long revision, long expiry) {}

    public List<AiToolVO> list(long user) {
        List<AiToolVO> tools = new ArrayList<>();
        store.active(user).forEach((key,m) -> {
            if (m.v2() && !store.available(user,m)) return;
            for (var t : m.tools()) {
                if (!m.workflow(t.name())) continue;
                var vo = new AiToolVO();
                vo.setId("ext:" + key + ":" + t.name());
                vo.setName(m.name()+" · "+t.name());
                vo.setOrigin("user");
                vo.setRenderType("text");
                vo.setDescription(t.description());
                vo.setInputSchema(t.inputSchema());
                vo.setOutbound(m.allows("network"));
                vo.setAgentCallable(!m.v2() && (!m.allows("storage") || m.allows("network")));
                vo.setRequiresModel(false);
                vo.setInsertable(true);
                tools.add(vo);
            }
        });
        return tools;
    }

    public AiToolResult run(String id, AiToolContext ctx, AiToolRequest req, boolean agent) {
        if (!id.matches("ext:[1-9][0-9]{0,17}:[a-zA-Z0-9_.-]{1,64}")) throw ExtensionStore.missing();
        String[] tokens = id.split(":",3);
        long user = ctx.userId();
        var item = store.installed(user,Long.parseLong(tokens[1]));
        String status = "error";
        try {
            var tool = item.manifest().tools().stream().filter(t -> t.name().equals(tokens[2]))
                    .findFirst().orElseThrow(ExtensionStore::missing);
            var result = execute(item,tool,id,ctx,req,agent);
            status = result.getRenderType().equals("preview") ? "preview" : "success";
            return result;
        } finally {
            store.log(user,id,status);
        }
    }

    private AiToolResult execute(ExtensionStore.Installed item, Manifest.Tool tool, String id,
                                 AiToolContext ctx, AiToolRequest req, boolean agent) {
        var m = item.manifest();
        if (agent && (m.allows("network") || m.allows("storage"))) throw new BizException("此操作需要手动运行");
        if (m.v2()) {
            store.check(ctx.userId(),m);
            if (agent || !m.workflow(tool.name())) throw ExtensionStore.missing();
            var data=PlatformController.local(item,tool,json.valueToTree(req.getParams().getOrDefault("args",Map.of())),js,json);
            var text=data.path("text").asText();
            return AiToolResult.text(text,"",true).fields(tool.extract(data,text));
        }
        var note = ctx.requireNote(req.getNoteId());
        JsonNode args = json.valueToTree(req.getParams().getOrDefault("args", Map.of()));
        Arguments.validate(tool.inputSchema(),args);
        long user = ctx.userId();
        if ("mcp".equals(m.runtime())) {
            if (m.endpoint()==null) throw new BizException("请先在服务连接中核对并绑定个人 MCP 地址");
            String preview = tool.name()+"\n"+args.toPrettyString();
            var pending = authorize(user,id,req,m.endpoint(),preview,item.revision());
            if (pending != null) return pending;
            var response = remote.call(m.endpoint(),tool.name(),args);
            StringJoiner text = new StringJoiner("\n");
            for (var part : response.path("content"))
                if (part.path("text").isTextual()) text.add(part.get("text").textValue());
            var fields=tool.extract(response.get("structuredContent"),text.toString());
            // A structured response may also contain private keys. Never stringify it as step text.
            if (text.length()==0) text.add(fields.isEmpty() ? "工具已执行，没有文本结果" : store.encode(fields));
            return AiToolResult.text(text.toString(),"",true).fields(fields);
        }
        ObjectNode input = json.createObjectNode().put("tool",tool.name());
        input.set("args",args);
        if (m.allows("note.read")) input.putObject("note").put("title",note.getTitle()).put("content",note.getContent());
        if (m.allows("selection.read")) input.put("selection",Objects.toString(req.getSelection(),""));
        if (m.allows("storage")) input.set("storage",item.state());
        var output = js.run(item.source(),input);
        if (output.has("request")) {
            if (!m.allows("network")) throw new BizException("插件未申请联网权限");
            var request = output.get("request");
            String target = remote.destination(m.endpoint(),request);
            if (!m.endpoint().equals(target)) throw new BizException("请求地址必须与安装时授权的 endpoint 一致");
            var pending = authorize(user,id,req,target,request.toPrettyString(),item.revision());
            if (pending != null) return pending;
            input.set("response",remote.http(m.endpoint(),request));
            output = js.run(item.source(),input);
            if (output.has("request")) throw new BizException("一次执行只允许一个请求，收到响应后请返回 text");
        } else if (req.getParams().containsKey("confirmation")) {
            throw new BizException("请求已变化，请重新预览");
        }
        if (output.has("ui")) {
            if (!m.allows("ui")) throw new BizException("插件未申请界面权限");
            validateTable(output.get("ui"));
        }
        var fields=tool.extract(output.get("outputs"),output.path("text").asText());
        if (output.has("storage")) {
            if (!m.allows("storage")) throw new BizException("插件未申请存储权限");
            store.save(user,item,output.get("storage"));
        }
        return AiToolResult.extension(output.path("text").asText(),output.get("ui")).fields(fields);
    }

    private synchronized AiToolResult authorize(long user,String tool,AiToolRequest req,String destination,
                                                 String preview,long revision) {
        long now = System.currentTimeMillis();
        approvals.values().removeIf(p -> p.expiry()<=now);
        Object token = req.getParams().get("confirmation");
        if (token == null) {
            if (preview.length()>100000) throw new BizException("请求过大，请缩小选区");
            if (approvals.size()>=256) approvals.remove(approvals.keySet().iterator().next());
            var next = new Approval(UUID.randomUUID().toString(),tool,req.getNoteId(),destination,preview,revision,now+120000);
            approvals.put(user,next);
            return AiToolResult.preview(destination,preview,next.token());
        }
        var prior = approvals.get(user);
        if (prior == null || !prior.token().equals(token) || !prior.tool().equals(tool) || !prior.note().equals(req.getNoteId())
                || !prior.destination().equals(destination) || !prior.preview().equals(preview) || prior.revision()!=revision)
            throw new BizException("请求已变化或预览已过期，请重新预览");
        approvals.remove(user);
        return null;
    }

    public AiToolResult simulate(long user,long release,String name,JsonNode args) {
        var item=store.download(user,release);
        if (!"js".equals(item.manifest().runtime())) throw new BizException("仅支持本地 JS 模拟");
        var t=item.manifest().tools().stream().filter(x->x.name().equals(name)).findFirst().orElseThrow(ExtensionStore::missing);
        Arguments.validate(t.inputSchema(),args);
        var input=json.createObjectNode().put("tool",name);
        input.set("args",args);
        if (item.manifest().allows("note.read")) input.putObject("note").put("title","阅读记录").put("content","观察先于解释");
        if (item.manifest().allows("selection.read")) input.put("selection","观察先于解释");
        if (item.manifest().allows("storage")) input.putObject("storage");
        var out=js.run(item.source(),input);
        if (out.has("request")) throw new BizException("模拟测试不会发起网络请求");
        if (out.has("ui")) validateTable(out.get("ui"));
        return AiToolResult.of("sample",Map.of("text",out.path("text"),"outputs",t.extract(out.get("outputs"),out.path("text").asText())));
    }

    private static void validateTable(JsonNode ui) {
        var columns = ui.path("columns");
        var rows = ui.path("rows");
        if (!columns.isArray() || columns.isEmpty() || columns.size()>20 || !rows.isArray() || rows.size()>200
                || ui.has("title") && !ui.get("title").isTextual()) throw new BizException("插件表格格式错误或超过 200 行、20 列");
        for (var label : columns) if (!label.isTextual()) throw new BizException("列名须为文本");
        for (var row : rows) {
            if (!row.isArray() || row.size()!=columns.size()) throw new BizException("表格列数不一致");
            for (var cell : row) if (!cell.isTextual()) throw new BizException("单元格须为文本");
        }
    }
}
