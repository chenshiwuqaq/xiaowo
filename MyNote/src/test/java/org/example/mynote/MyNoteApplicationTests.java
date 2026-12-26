package org.example.mynote;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.mynote.ai.OpenAiClient;
import org.example.mynote.common.BizException;
import org.example.mynote.common.UserContext;
import org.example.mynote.dao.NoteDAO;
import org.example.mynote.dao.UserDAO;
import org.example.mynote.dto.*;
import org.example.mynote.entity.NoteDO;
import org.example.mynote.entity.UserDO;
import org.example.mynote.service.AiConfigService;
import org.example.mynote.service.AiService;
import org.example.mynote.service.UserService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:companion;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.password=",
        "spring.sql.init.mode=never",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "mynote.jwt.secret=isolated-jwt-test-fixture-000000000000000",
        "mynote.crypto.aes-key=isolated-test-fixture"
})
class MyNoteApplicationTests {

    @Autowired UserDAO users;
    @Autowired NoteDAO notes;
    @Autowired UserService profiles;
    @Autowired AiConfigService models;
    @Autowired AiService ai;
    @Autowired ObjectMapper json;
    @MockBean OpenAiClient client;
    Long userId;
    Long noteId;

    private Long createUser() {
        var user = new UserDO();
        user.setAccount(UUID.randomUUID().toString());
        user.setUsername("test");
        user.setPassword("test");
        user.setAiFeatureMap("{\"1\":{\"references\":true}}");
        return users.save(user).getId();
    }

    @BeforeEach
    void setUp() {
        userId = createUser();
        UserContext.set(userId);
        var note = new NoteDO();
        note.setUserId(userId);
        note.setTitle("自定义标题");
        note.setContent("原文，原文");
        note.setFolderId(0L);
        note.setDeleted(false);
        note.setNoteType(3);
        noteId = notes.save(note).getId();
    }

    @AfterEach
    void clear() {
        UserContext.clear();
    }

    private Long model(Long owner, String name) {
        var dto = new AiConfigSaveDTO();
        dto.setApiKey("test-fixture");
        dto.setProviderCode("mock");
        dto.setModelName(name);
        dto.setBaseUrl("https://example.invalid");
        return models.save(owner, dto).getId();
    }

    private SettingsDTO settings() {
        var dto = new SettingsDTO();
        dto.setFontSize(16);
        dto.setDailyGoal(500);
        return dto;
    }

    @Test
    void independentModelsSurviveSettingsAndDefaultChanges() throws Exception {
        model(userId, "first");
        var dto = settings();
        dto.setFeatureModels(Map.of("completion", model(userId, "quick"), "continue", model(userId, "long"),
                "polish", model(userId, "edit"), "expand", model(userId, "more")));
        profiles.updateSettings(dto);
        var writing = settings();
        writing.setAiAutomatic(true);
        writing.setAiToolbar(false);
        profiles.updateSettings(writing);
        models.setDefault(userId, model(userId, "second"));
        var saved = json.readTree(profiles.getProfile().getAiFeatureMap());
        assertTrue(saved.path("1").path("references").asBoolean());
        assertTrue(saved.path("automatic").asBoolean());
        assertFalse(saved.path("toolbar").asBoolean(true));
        assertEquals("second", models.forFeature(userId, "chat").getModelName());
        assertEquals("quick", models.forFeature(userId, "completion").getModelName());
        when(client.chatOnce(any(), anyList())).thenReturn("回答");
        var action = new AiActionDTO();
        action.setNoteId(noteId);
        action.setAction("continue");
        assertEquals("long", ai.action(userId, action).getModel());
        var rewrite = new AiRewriteDTO();
        rewrite.setNoteId(noteId);
        rewrite.setSelection("原文");
        rewrite.setAction("polish");
        assertEquals("edit", ai.rewrite(userId, rewrite).getModel());
        rewrite.setAction("expand");
        assertEquals("more", ai.rewrite(userId, rewrite).getModel());
        rewrite.setAction("shrink");
        assertEquals("second", ai.rewrite(userId, rewrite).getModel());
    }

    @Test
    void rejectsForeignModelsAndNeverSilentlyReplacesDeletedOnes() {
        model(userId, "default");
        var dto = settings();
        dto.setFeatureModels(Map.of("completion", model(createUser(), "foreign")));
        assertThrows(BizException.class, () -> profiles.updateSettings(dto));
        Long id = model(userId, "selected");
        dto.setFeatureModels(Map.of("completion", id));
        profiles.updateSettings(dto);
        models.delete(userId, id);
        assertThrows(BizException.class, () -> models.forFeature(userId, "completion"));
        assertEquals("default", models.forFeature(userId, "expand").getModelName());
        dto.setFeatureModels(java.util.Collections.singletonMap("completion", null));
        profiles.updateSettings(dto);
        assertEquals("default", models.forFeature(userId, "completion").getModelName());
    }

    @Test
    void editorFontPersistsWithoutDroppingAiPreferences() throws Exception {
        var dto = settings();
        dto.setEditorFont("serif");
        profiles.updateSettings(dto);
        assertEquals("serif", profiles.getProfile().getEditorFont());
        var saved = json.readTree(profiles.getProfile().getAiFeatureMap());
        assertTrue(saved.path("1").path("references").asBoolean());
        assertFalse(saved.has("editorFont"));
        profiles.updateSettings(settings());
        assertEquals("serif", profiles.getProfile().getEditorFont());
        dto.setEditorFont("unsupported");
        assertThrows(BizException.class, () -> profiles.updateSettings(dto));
    }

    @Test
    void predictionUsesOnlyCurrentDraftAndRejectsUnownedNotes() {
        var draft = new AiCompletionDTO(noteId, "临时标题", 3, "还剩", "放学了", null, 4L);
        assertThrows(BizException.class, () -> ai.completion(createUser(), draft));
        assertThrows(BizException.class, () -> ai.completion(userId, draft));
        verifyNoInteractions(client);
        model(userId, "quick");
        when(client.complete(any(), anyList())).thenAnswer(call -> {
            java.util.List<OpenAiClient.Message> messages = call.getArgument(1);
            assertEquals(2, messages.size());
            assertTrue(messages.get(0).getContent().contains("小说"));
            String context = messages.get(1).getContent();
            assertTrue(context.contains("临时标题") && context.contains("还剩") && context.contains("放学了"));
            assertFalse(context.contains("原文"));
            return "三天。";
        });
        assertEquals("三天。", ai.completion(userId, draft));
        doReturn("[SKIP]", "一\n二", "字".repeat(61)).when(client).complete(any(), anyList());
        for (int i = 0; i < 3; i++) assertEquals("", ai.completion(userId, draft));
        assertEquals("原文，原文", notes.findById(noteId).orElseThrow().getContent());
    }

    @Test
    void onlyReplacesSelectedOccurrenceAndKeepsTitle() {
        var dto = new AiApplyDTO();
        dto.setNoteId(noteId);
        dto.setOriginal("原文");
        dto.setRevised("修改");
        dto.setOffset(2);
        assertThrows(BizException.class, () -> ai.applyRewrite(userId, dto));
        dto.setOffset(3);
        var detail = ai.applyRewrite(userId, dto);
        assertEquals("原文，修改", detail.getContent());
        assertEquals("自定义标题", detail.getTitle());
    }

}
