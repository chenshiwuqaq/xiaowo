package org.example.mynote.plugin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.mynote.ai.NoteMaterials;
import org.example.mynote.common.BizException;
import org.example.mynote.config.AppProperties;
import org.example.mynote.dao.NoteDAO;
import org.example.mynote.dto.AiNotesDTO.Source;
import org.example.mynote.dto.AiToolRunDTO;
import org.example.mynote.entity.AiToolDO;
import org.example.mynote.entity.NoteDO;
import org.example.mynote.plugin.ext.*;
import org.example.mynote.service.AiConfigService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SelectedNotesTest {
    private final ObjectMapper json = new ObjectMapper();
    private final NoteDAO notes = mock(NoteDAO.class);
    private final ToolCatalog catalog = mock(ToolCatalog.class);
    private final ExtensionStore installed = mock(ExtensionStore.class);
    private final RemoteTools remote = mock(RemoteTools.class);
    private final JsRunner js = mock(JsRunner.class);
    private final ExtensionRuntime runtime = new ExtensionRuntime(installed,json,remote,js);
    private final AiToolRegistry registry = new AiToolRegistry(runtime,json,null,List.of(),null,notes,null,
            mock(AiConfigService.class),null,new AppProperties());
    private final Source first = new Source(null,null,"甲","草稿一");
    private final Source second = new Source(null,null,"乙","草稿二");

    SelectedNotesTest() {
        var store = spy(new PluginStore(null,json));
        doReturn(List.of()).when(store).grants(1L);
        doReturn(1L).when(store).start(eq(1L),anyString());
        doNothing().when(store).end(eq(1L),anyString());
        ReflectionTestUtils.setField(registry,"composition",new Composition(catalog,store,json,runtime,null));
    }

    private AiToolRunDTO request(String kind, Set<String> access, AiToolDO local, PluginSpec spec, JsonNode schema) {
        String id = schema==null ? "user:review" : "ext:17:review";
        var info = new ToolCatalog.Tool(id,new PluginSpec.Target("fixture","review",1,"整理"),"test",kind,"1",
                true,true,false,kind.equals("mcp"),access,List.of(),List.of(),"1");
        when(catalog.index(1L)).thenReturn(new ToolCatalog.Index(Map.of(id,new ToolCatalog.Entry(info,local,spec,schema))));
        var dto = new AiToolRunDTO();
        dto.setId(id);
        dto.setNoteId(99L);
        dto.setSelection("未勾选的内容");
        dto.setSources(List.of(first,second));
        return dto;
    }

    @Test void promptUsesOnlyOrderedSelectionAndRebalancesRepeatedPlaceholders() {
        var tool = new AiToolDO();
        tool.setSystemPrompt("整理");
        tool.setUserTemplate("{{title}} {{note}} {{siblings}} {{selected}} {{selection}} {{markdown}}");
        var dto = request("prompt",PluginSpec.NOTE,tool,PluginSpec.EMPTY,null);
        dto.setParams(Map.of("inspect",true));
        var before = json.valueToTree(registry.run(1L,dto).getData());
        String text = before.path("text").asText();
        assertTrue(text.startsWith("甲、乙"));
        assertEquals(5,text.split("草稿一",-1).length-1);
        assertEquals(5,text.split("草稿二",-1).length-1);
        assertFalse(text.contains("未勾选"));
        dto.setSources(List.of(second,first));
        dto.setParams(Map.of("inspect",true,"expected",before.path("expected").asText()));
        assertThrows(BizException.class,()->registry.run(1L,dto));
        dto.setParams(Map.of("inspect",true));
        dto.setSources(List.of(new Source(null,null,"长篇","开头"+"🌻".repeat(29000)+"结尾"),second));
        var result = registry.run(1L,dto);
        text = json.valueToTree(result.getData()).path("text").asText();
        assertTrue(text.length()<=100000 && text.contains("省略") && text.contains("结尾"));
        assertTrue(text.codePoints().noneMatch(c -> c>=0xD800 && c<=0xDFFF));
        assertEquals(5,text.split("草稿二",-1).length-1);
        verifyNoInteractions(notes);
    }

    @Test void flowUsesCloudVersionsAndIgnoresInjectedContent() {
        var spec = new PluginSpec(1,null,null,null,List.of(
                new PluginSpec.Step("a","preview","预览",null,null,Map.of("text","selected"))),null,null);
        var dto = request("flow",Set.of("selected"),new AiToolDO(),spec,null);
        dto.setSources(List.of(new Source(2L,1L,null,"伪造"),new Source(3L,1L,null,null)));
        NoteDO a = new NoteDO(), b = new NoteDO();
        a.setId(2L); a.setRevision(1L); a.setTitle("甲"); a.setContent("云端一");
        b.setId(3L); b.setRevision(1L); b.setTitle("乙"); b.setContent("云端二");
        when(notes.findByIdInAndUserIdAndDeletedFalse(List.of(2L,3L),1L)).thenReturn(List.of(b,a));
        assertEquals("[1]《甲》\n云端一\n\n[2]《乙》\n云端二", json.valueToTree(registry.run(1L,dto).getData()).path("text").asText());
        a.setRevision(2L);
        assertThrows(BizException.class,()->registry.run(1L,dto));
        when(notes.findByIdInAndUserIdAndDeletedFalse(List.of(2L,3L),1L)).thenReturn(List.of(b));
        assertThrows(BizException.class,()->registry.run(1L,dto));
        assertThrows(BizException.class,()->NoteMaterials.resolve(notes,1L,List.of(first,dto.getSources().get(0))));
    }

    private AiToolRunDTO extension(String kind, Set<String> access) throws Exception {
        var schema = json.readTree("""
                {"type":"object","properties":{"text":{"type":"string","maxLength":120}}}
                """);
        var manifest = new Manifest("fixture","整理","","1",kind,access,"https://example.invalid",
                List.of(new Manifest.Tool("review","",schema)));
        when(installed.installed(1L,17L)).thenReturn(new ExtensionStore.Installed(17L,manifest,"code",json.createObjectNode(),1L));
        return request(kind,access,null,PluginSpec.EMPTY,schema);
    }

    @Test void installedJavascriptRespectsReadPermissionsAndArgumentLimit() throws Exception {
        when(js.run(eq("code"),any())).thenReturn(json.createObjectNode().put("text","ok"));
        var both = extension("js",Set.of("selection.read","note.read"));
        registry.run(1L,both);
        var argsOnly = extension("js",Set.of());
        argsOnly.setSources(List.of(new Source(null,null,"长篇","正文".repeat(150)),second));
        argsOnly.setParams(Map.of("contextField","text"));
        var result = registry.run(1L,argsOnly);
        assertTrue(json.valueToTree(result).path("condensed").asBoolean());
        var capture = ArgumentCaptor.forClass(JsonNode.class);
        verify(js,times(2)).run(eq("code"),capture.capture());
        var full = capture.getAllValues().get(0);
        assertEquals("[1]《甲》\n草稿一\n\n[2]《乙》\n草稿二",full.path("selection").asText());
        assertEquals(full.path("selection"),full.path("note").path("content"));
        var args = capture.getValue();
        assertFalse(args.has("note") || args.has("selection"));
        String value = args.path("args").path("text").asText();
        assertTrue(value.length()<=120 && value.contains("省略") && value.contains("草稿二"));
        argsOnly.setParams(Map.of("contextField","text","args",Map.of("text","手动输入")));
        assertThrows(BizException.class,()->registry.run(1L,argsOnly));
    }

    @Test void remotePreviewDisplaysActualNotesBeforeAnyNetworkCall() throws Exception {
        var dto = extension("mcp",Set.of("network"));
        dto.setParams(Map.of("contextField","text"));
        var preview = registry.run(1L,dto);
        assertEquals("preview",preview.getRenderType());
        String text = json.valueToTree(preview.getData()).path("text").asText();
        assertTrue(text.contains("草稿一") && text.contains("草稿二") && !text.contains("未勾选"));
        verifyNoInteractions(remote);
    }
}
