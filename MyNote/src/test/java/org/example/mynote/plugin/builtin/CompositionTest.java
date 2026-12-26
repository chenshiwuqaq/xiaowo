package org.example.mynote.plugin.builtin;

import com.fasterxml.jackson.databind.*;
import org.example.mynote.ai.*;
import org.example.mynote.common.BizException;
import org.example.mynote.entity.NoteDO;
import org.example.mynote.plugin.*;
import org.example.mynote.plugin.ext.Manifest;
import org.example.mynote.vo.*;
import org.junit.jupiter.api.Test;
import java.net.http.*;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.example.mynote.plugin.PluginSpec.*;

class CompositionTest {
    final ObjectMapper json=new ObjectMapper();
    final AiToolContext ctx=mock(AiToolContext.class);

    @Test void typesAndProjection() throws Exception {
        for (var type:Map.of("text","\"abc\"","number","12","boolean","false","list","[\"one\",\"two\"]").entrySet()) {
            var f=new Field("result","结果",type.getKey(),"",true,"result",true,null);
            fields(List.of(f),false);
            f.validate(json.readTree(type.getValue()));
            assertThrows(BizException.class,()->f.validate(null));
            assertThrows(BizException.class,()->f.validate(json.readTree("{}")));
            assertThrows(BizException.class,()->fields(List.of(f,f),false));
            var t=new Manifest.Tool("analyze","",json.readTree("{\"type\":\"object\"}"),null,List.of(f));
            var data=json.createObjectNode().put("private","hidden").put("token","private");
            data.set("result",json.readTree(type.getValue()));
            assertEquals(Set.of("result"),t.extract(data,"").keySet());
        }
        assertThrows(BizException.class,()->key("storage"));
        assertThrows(BizException.class,()->checkPublic("Bearer fake-credential"));
    }

    @Test void localTrialAndInvalidSteps() {
        var a=new Step("a","source",null,null,null,Map.of("text","selected"));
        var b=new Step("b","trim",null,null,null,Map.of("text","step.a.text"));
        new PluginSpec(1,null,null,null,List.of(a,b),null,null).check(FLOW,null);
        for (var steps:List.of(List.of(a,a),List.of(b,a),List.of(b),
                List.of(new Step("a","source",null,null,null,Map.of("text","step.a.text")))))
            assertThrows(BizException.class,()->new PluginSpec(1,null,null,null,steps,null,null).check(FLOW,null));
    }

    @Test @SuppressWarnings("unchecked")
    void fiveLegacyExamplesAndOfficialAdapter() throws Exception {
        var note=new NoteDO();
        note.setTitle("阅读记录");
        note.setContent("- [ ] 整理\n- [ ] 整理\n问题？\n问题？\n已解决");
        when(ctx.requireNote(2L)).thenReturn(note);
        when(ctx.userId()).thenReturn(1L);
        var model=mock(OpenAiClient.class);
        when(ctx.currentRuntime()).thenReturn(new AiRuntimeConfig("localhost","fixture","",null,null,"test"));
        when(ctx.openAiClient()).thenReturn(model);
        when(model.chatOnce(any(),anyList(),any())).thenReturn("模拟综述");
        var refs=mock(AiToolPlugin.class);
        var item=new ReferenceVO();
        item.setTitle("来源");
        var response=new ReferenceResultVO();
        response.setItems(List.of(item));
        when(refs.run(any(),any())).thenReturn(AiToolResult.references(response));
        var md=new MarkdownTools();
        Map<String,AiToolPlugin> builtins=Map.of("tasks",md.tasksTool(),"references",refs);
        var client=mock(HttpClient.class);
        HttpResponse<String> ok=mock(HttpResponse.class);
        when(ok.statusCode()).thenReturn(200);
        when(ok.body()).thenReturn("{\"code\":0}");
        when(client.send(any(),any(HttpResponse.BodyHandler.class))).thenReturn(ok);
        var sender=new FeishuTool(json,client,k->k.contains("GROUP")?"测试群":"https://open.feishu.cn/open-apis/bot/v2/hook/fake");
        String previous="";
        for (var name:List.of("agenda","questions","review","digest","share")) {
            var file=Path.of("../Mynote_UI/src/plugins",name+".json");
            var code=json.readTree(Files.readString(file)).get("systemPrompt").asText();
            var flow=Workflow.parse(code);
            var result=flow.execute(ctx,new AiToolRequest(2L,null,null,null),builtins,json,sender,true);
            var data=json.valueToTree(result.getData());
            switch(name) {
                case "agenda" -> assertEquals("## 行动清单\n- [ ] 整理",data.path("text").asText());
                case "questions" -> assertEquals("1. 问题？\n",data.path("text").asText());
                case "review" -> assertEquals("模拟综述",data.path("text").asText());
                default -> {
                    assertEquals("preview",result.getRenderType());
                    assertEquals("测试群",data.path("destination").asText());
                    previous=data.path("text").asText();
                    assertEquals("阅读记录\n\n"+(name.equals("digest")?"今日待办\n- [ ] 整理":note.getContent()),previous);
                }
            }
        }
        verifyNoInteractions(client);
        var delivery=new DeliveryPlugin(sender);
        var args=Map.of("text",previous);
        var preview=delivery.run(ctx,new AiToolRequest(2L,null,null,Map.of("args",args)));
        assertEquals(previous,json.valueToTree(preview.getData()).get("text").asText());
        var params=Map.<String,Object>of("confirmation",json.valueToTree(preview.getData()).get("confirmation").asText(),"args",args);
        delivery.run(ctx,new AiToolRequest(2L,null,null,params));
        assertThrows(BizException.class,()->delivery.run(ctx,new AiToolRequest(2L,null,null,params)));
        verify(client,times(1)).send(any(),any(HttpResponse.BodyHandler.class));
    }
}
