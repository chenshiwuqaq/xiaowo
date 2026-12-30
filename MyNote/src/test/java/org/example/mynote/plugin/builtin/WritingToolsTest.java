package org.example.mynote.plugin.builtin;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.mynote.ai.*;
import org.example.mynote.common.BizException;
import org.example.mynote.dao.*;
import org.example.mynote.dto.*;
import org.example.mynote.entity.*;
import org.example.mynote.plugin.*;
import org.example.mynote.service.*;
import org.example.mynote.service.impl.*;
import org.junit.jupiter.api.Test;

import java.net.http.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WritingToolsTest {
    final ObjectMapper json = new ObjectMapper();
    final NoteDAO notes = mock(NoteDAO.class);
    final AiToolDAO tools = mock(AiToolDAO.class);
    final OpenAiClient llm = mock(OpenAiClient.class);
    final AiConfigService models = mock(AiConfigService.class);
    final MarkdownTools md = new MarkdownTools();
    final AiToolRegistry registry = new AiToolRegistry(mock(org.example.mynote.plugin.ext.ExtensionRuntime.class), json, null, List.of(md.tasksTool(), md.outlineTool()),
            tools, notes, llm, models, null, null);

    @Test void validation() {
        assertNull(Workflow.parse("普通提示词"));
        for (String code : List.of("#!xw/2\nnote", "#!xw/1\nnote\nexec test", "#!xw/1\nnote\nfeishu\ntrim",
                "#!xw/1\nnote\nai text\nfeishu", "#!xw/1\nnote\ntake 99999", "#!xw/1\nnote" + "\ntrim".repeat(25)))
            assertThrows(BizException.class, () -> Workflow.parse(code));
    }

    @Test void publishInstallExecuteAndDelegate() {
        var market = mock(MarketPluginDAO.class);
        var service = new MarketServiceImpl(market, mock(MarketLikeDAO.class), mock(MarketCommentDAO.class),
                mock(MarketUseDAO.class), tools, new AiToolServiceImpl(tools), mock(UserDAO.class));
        when(market.save(any())).thenAnswer(call -> {
            MarketPluginDO row = call.getArgument(0);
            row.setId(10L);
            when(market.findById(10L)).thenReturn(Optional.of(row));
            return row;
        });
        when(tools.save(any())).thenAnswer(call -> {
            AiToolDO row = call.getArgument(0);
            assertEquals(2L, row.getUserId());
            row.setId(21L);
            when(tools.findFirstByUserIdAndToolId(2L, "agenda")).thenReturn(row);
            when(tools.findByUserIdOrderBySortOrderAscIdAsc(2L)).thenReturn(List.of(row));
            return row;
        });
        var dto = new MarketPluginSaveDTO();
        dto.setToolId("agenda");
        dto.setName("待办");
        dto.setCategory(0);
        dto.setSystemPrompt("#!xw/1\ntasks\nunique\ntake 1");
        service.publish(1L, dto);
        service.use(2L, 10L);
        var note = new NoteDO();
        note.setContent("~~~\n- [ ] ignored\n~~~\n- [x] done\n- [ ] first\n- [ ] second");
        when(notes.findFirstByIdAndUserId(3L, 2L)).thenReturn(note);
        var run = new AiToolRunDTO();
        run.setId("user:agenda");
        run.setNoteId(3L);
        assertEquals("- [ ] first", ((Map<?,?>) registry.run(2L, run).getData()).get("text"));
        assertThrows(BizException.class, () -> registry.run(1L, run));
        run.setNoteId(4L);
        assertThrows(BizException.class, () -> registry.run(2L, run));
        when(models.forFeature(2L, "agent")).thenReturn(new AiRuntimeConfig("test","mock","",null,null,"test"));
        when(llm.chatOnce(any(), anyList(), any())).thenReturn("{\"tool\":\"user:agenda\"}",
                "{\"answer\":\"ok\"}", "{\"tool\":\"user:unknown\"}");
        var agent = new WritingAgent(registry, models, llm, notes, json);
        var task = new WritingAgent.Request(3L, "整理待办", Set.of("user:agenda"), null, null);
        assertEquals(List.of("user:agenda"), agent.run(2L, task).steps());
        assertThrows(BizException.class, () -> agent.run(2L, task));
    }

    @Test @SuppressWarnings("unchecked")
    void deliveryRequiresFreshPreview() throws Exception {
        var client = mock(HttpClient.class);
        HttpResponse<String> ok = mock(HttpResponse.class);
        when(ok.statusCode()).thenReturn(200);
        when(ok.body()).thenReturn("{\"code\":0}");
        when(client.send(any(), any(HttpResponse.BodyHandler.class))).thenReturn(ok);
        var sender = new FeishuTool(json, client, k -> k.contains("GROUP") ? "测试" :
                "https://open.feishu.cn/open-apis/bot/v2/hook/fake");
        var preview = sender.previewOrSend(1L, new AiToolRequest(2L,null,null,null), "hello");
        var token = ((Map<?,?>) preview.getData()).get("confirmation");
        var request = new AiToolRequest(2L,null,null,Map.of("confirmation",token));
        assertThrows(BizException.class, () -> sender.previewOrSend(1L, request, "changed"));
        assertThrows(BizException.class, () -> sender.previewOrSend(3L, request, "hello"));
        verifyNoInteractions(client);
        sender.previewOrSend(1L, request, "hello");
        assertThrows(BizException.class, () -> sender.previewOrSend(1L, request, "hello"));
        verify(client, times(1)).send(any(), any(HttpResponse.BodyHandler.class));
    }
}
