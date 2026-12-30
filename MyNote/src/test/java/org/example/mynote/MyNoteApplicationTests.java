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
import org.example.mynote.service.NoteService;
import org.example.mynote.service.NoteTypeService;
import org.example.mynote.service.StatsService;
import org.example.mynote.service.GrowthService;
import org.example.mynote.ai.NoteContextBuilder;
import org.springframework.mock.web.MockMultipartFile;
import java.util.List;
import java.util.Set;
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
    @Autowired org.example.mynote.service.AuthService auth;
    @Autowired NoteTypeService types;
    @Autowired StatsService stats;
    @Autowired NoteService library;
    @Autowired GrowthService growth;
    @Autowired NoteContextBuilder context;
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

    @Test
    void selectedNotesUseOnlyOrderedOwnedFullTextsAndCheckRevisions() {
        model(userId, "default");
        var doc = new NoteSaveDTO();
        doc.setTitle("另一篇");
        doc.setContent("a".repeat(4100) + "中间内容" + "b".repeat(3000));
        var other = library.create(doc);
        doc.setContent("同目录未选内容");
        library.create(doc);
        var first = new AiNotesDTO.Source(other.getId(), Long.valueOf(other.getRevision()), null, null);
        var second = new AiNotesDTO.Source(noteId, 1L, null, null);
        var history = List.of(new AiNotesDTO.Turn("上次问题", "上次回答"));
        when(client.fullText(any(), anyList())).thenAnswer(call -> {
            List<OpenAiClient.Message> messages = call.getArgument(1);
            assertEquals(4, messages.size());
            assertEquals("上次回答", messages.get(2).getContent());
            var input = messages.get(3).getContent();
            assertTrue(input.contains("中间内容"));
            assertTrue(input.indexOf("中间内容") < input.indexOf("原文，原文"));
            assertFalse(input.contains("同目录未选内容"));
            return "综合回答";
        });
        assertEquals("综合回答", ai.notes(userId, new AiNotesDTO("chat", List.of(first, second), "比较", history)).getRevised());
        var foreign = notes.findById(noteId).orElseThrow();
        foreign.setUserId(createUser());
        notes.save(foreign);
        assertThrows(BizException.class, () -> ai.notes(userId, new AiNotesDTO("chat", List.of(first, second), "比较", history)));
        var stale = new AiNotesDTO.Source(other.getId(), 9999L, null, null);
        assertThrows(BizException.class, () -> ai.notes(userId, new AiNotesDTO("polish", List.of(stale), "", List.of())));
        assertThrows(BizException.class, () -> ai.notes(userId, new AiNotesDTO("chat", List.of(first, first), "比较", history)));
        verify(client, times(1)).fullText(any(), anyList());
    }

    @Test
    void selectedPolishIsPreviewOnlyAndSupportsLocalDrafts() {
        model(userId, "default");
        var cloud = new AiNotesDTO.Source(noteId, 1L, null, null);
        var local = new AiNotesDTO.Source(null, null, "本机", "本机原文");
        when(client.fullText(any(), anyList())).thenReturn("改后");
        for (var source : List.of(cloud, local)) {
            var preview = ai.notes(userId, new AiNotesDTO("polish", List.of(source), "简洁", List.of()));
            assertEquals(source == cloud ? "原文，原文" : "本机原文", preview.getOriginal());
            assertEquals("改后", preview.getRevised());
        }
        assertEquals("原文，原文", library.detail(noteId).getContent());
        var large = new AiNotesDTO.Source(null, null, "大稿", "字".repeat(60000));
        assertTrue(ai.notes(userId, new AiNotesDTO("chat", List.of(large, local), "比较", List.of())).getExplanation().contains("摘录"));
        assertThrows(BizException.class, () -> ai.notes(userId, new AiNotesDTO("polish", List.of(cloud, local), "", List.of())));
        verify(client, times(3)).fullText(any(), anyList());
    }

    @Test
    void connectionCheckUsesEditsAndKeepsStoredKeyAtOriginalAddress() {
        Long id = model(userId, "stored");
        var dto = new AiTestDTO();
        dto.setId(id);
        dto.setBaseUrl("https://example.invalid/");
        dto.setModelName("edited");
        when(client.chatOnce(any(), anyList())).thenAnswer(call -> {
            var runtime = call.getArgument(0, org.example.mynote.ai.AiRuntimeConfig.class);
            assertEquals("edited", runtime.getModelName());
            assertEquals("test-fixture", runtime.getApiKey());
            return "好";
        });
        assertEquals(true, models.test(userId, dto).get("ok"));
        dto.setBaseUrl("https://another.invalid");
        assertThrows(BizException.class, () -> models.test(userId, dto));
        assertThrows(BizException.class, () -> models.test(createUser(), dto));
        var update = new AiConfigSaveDTO();
        update.setId(id);
        update.setBaseUrl(dto.getBaseUrl());
        update.setProviderCode("mock");
        update.setModelName("edited");
        assertThrows(BizException.class, () -> models.save(userId, update));
    }

    @Autowired org.example.mynote.util.JwtUtil tokens;

    @Test
    void recoveryRequiresACorrectAnswerInvalidatesSessionsAndLimitsRetries() throws Exception {
        var a = new RegisterDTO();
        a.setAccount("recovery123");
        a.setUsername("测试");
        a.setEmail("recover@example.invalid");
        a.setPassword("fixture-password");
        a.setQuestion("我的专属暗号？");
        a.setAnswer("fixture-answer");
        var session = auth.register(a);
        Long id = session.getUser().getId();
        assertEquals(id, tokens.parseUserId(session.getToken(), users));
        assertFalse(json.writeValueAsString(session).contains(a.getAnswer()));
        assertNotEquals(a.getAnswer(), users.findById(id).orElseThrow().getRecoveryHash());
        var reset = new ResetPasswordDTO();
        reset.setAccount(a.getAccount());
        reset.setAnswer("incorrect");
        reset.setNewPassword("replacement");
        for (int i = 0; i < 5; i++)
            assertEquals(1003, assertThrows(BizException.class, () -> auth.resetPassword(reset)).getCode());
        reset.setAnswer(a.getAnswer());
        assertEquals(1006, assertThrows(BizException.class, () -> auth.resetPassword(reset)).getCode());
        var login = new LoginDTO();
        login.setAccount(a.getAccount());
        login.setPassword(a.getPassword());
        assertEquals(id, auth.login(login).getUser().getId());
        UserContext.set(id);
        var change = new RecoveryUpdateDTO();
        change.setQuestion("新的专属暗号？");
        change.setAnswer("another-answer");
        change.setCurrentPassword("wrong");
        assertThrows(BizException.class, () -> auth.updateRecovery(change));
        change.setCurrentPassword(a.getPassword());
        auth.updateRecovery(change);
        assertEquals(change.getQuestion(), auth.recoveryQuestion(a.getAccount()));
        assertThrows(BizException.class, () -> auth.resetPassword(reset));
        reset.setAnswer(change.getAnswer());
        auth.resetPassword(reset);
        assertNull(tokens.parseUserId(session.getToken(), users));
        assertThrows(BizException.class, () -> auth.login(login));
        login.setPassword(reset.getNewPassword());
        assertEquals(id, tokens.parseUserId(auth.login(login).getToken(), users));
    }

    private SettingsDTO settings() {
        var dto = new SettingsDTO();
        dto.setFontSize(16);
        dto.setDailyGoal(500);
        return dto;
    }

    @Test
    void onlyNewAccountsResumeTheGuideUntilTheyFinishOrSkip() {
        assertEquals(0, profiles.getProfile().getGuideStep());
        assertEquals(0, profiles.moveGuide(1));
        var registration = new RegisterDTO();
        registration.setAccount("welcomeDemo");
        registration.setUsername("新用户");
        registration.setPassword("example123");
        registration.setEmail("welcome@example.test");
        registration.setQuestion("我的恢复口令是什么？");
        registration.setAnswer("only-for-test");
        var fresh = auth.register(registration).getUser();
        assertEquals(1, fresh.getGuideStep());
        UserContext.set(fresh.getId());
        assertEquals(2, profiles.moveGuide(2));
        assertEquals(3, profiles.moveGuide(3));
        assertEquals(2, profiles.moveGuide(2));
        growth.checkIn();
        var prefs = settings();
        prefs.setAiToolbar(false);
        prefs.setAiFeatureMap("{\"welcomeStepV1\":0}");
        assertEquals(2, profiles.updateSettings(prefs).getGuideStep());
        var login = new LoginDTO();
        login.setAccount(registration.getAccount());
        login.setPassword(registration.getPassword());
        assertEquals(2, auth.login(login).getUser().getGuideStep());
        assertThrows(BizException.class, () -> profiles.moveGuide(7));
        assertEquals(0, profiles.moveGuide(0));
        assertEquals(0, profiles.moveGuide(3));
        assertEquals(0, auth.login(login).getUser().getGuideStep());
        assertTrue(profiles.getProfile().getAiFeatureMap().contains("\"toolbar\":false"));
        assertTrue(growth.current().xp() > 0);
    }

    @Test
    void customTypesFollowAccountNotesImportsAndAssistant() {
        var original = profiles.getProfile().getNoteTypes();
        assertEquals(4, original.items().size());
        assertEquals(4, original.defaultId());
        assertEquals(List.of("references"), original.require(1).plugins());
        assertEquals(List.of("knowledge"), original.require(3).plugins());
        assertTrue(original.require(4).plugins().isEmpty());
        var plugins = List.of("knowledge", "user:review", "ext:17:walk");
        var edit = new NoteTypeService.Edit("旅行手册", "life", plugins, true);
        assertThrows(BizException.class, () -> types.save(null, edit, Set.of()));
        var catalog = types.save(null, edit, Set.copyOf(plugins));
        int id = catalog.defaultId();
        assertEquals(5, id);
        assertThrows(BizException.class, () -> types.save(null, edit, Set.copyOf(plugins)));
        var newNote = library.create(new NoteSaveDTO());
        assertEquals(id, newNote.getNoteType());
        var update = new NoteUpdateDTO();
        update.setNoteType(id);
        assertEquals("旅行手册", library.update(noteId, update).getNoteTypeName());
        var file = new MockMultipartFile("file", "test.md", "text/plain", "你好".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(1, library.importNotes(new MockMultipartFile[]{file}, 0L, id).getSuccess());
        assertEquals("life", context.build(userId, noteId).getMode());

        types.save(id, new NoteTypeService.Edit("田野调查", "research", List.of("references"), false), Set.of("references"));
        assertEquals("田野调查", library.detail(noteId).getNoteTypeName());
        assertTrue(library.list(null, null, null).stream().allMatch(n -> n.getNoteTypeName().equals("田野调查")));
        assertEquals("research", context.build(userId, noteId).getMode());
        var draft = new AiCompletionDTO(noteId, "标题", id, "前文", "", null, 1L);
        assertTrue(context.completion(userId, draft).get(1).getContent().contains("田野调查"));
        var home = stats.overview();
        assertEquals(3L, home.getTypeDistribution().stream().filter(t -> t.getName().equals("田野调查")).findFirst().orElseThrow().getCount());
        assertEquals("田野调查", home.getRecentNotes().get(0).getNoteTypeName());
        growth.checkIn();
        profiles.updateSettings(settings());
        assertEquals(List.of("references"), profiles.getProfile().getNoteTypes().require(id).plugins());
        UserContext.set(createUser());
        assertEquals(4, types.forUser(UserContext.require()).items().size());
        var dto = new NoteSaveDTO();
        dto.setNoteType(id);
        assertThrows(BizException.class, () -> library.create(dto));
        assertThrows(BizException.class, () -> library.importNotes(new MockMultipartFile[]{file}, 0L, id));
        assertThrows(BizException.class, () -> types.save(id, edit, Set.copyOf(plugins)));
    }

    @Test
    void builtinsKeepTheirIdsAndLegacyPluginChoices() {
        var preferences = settings();
        preferences.setAiFeatureMap("{\"1\":{\"references\":false,\"user:one\":true}}");
        profiles.updateSettings(preferences);
        assertEquals(List.of("user:one"), types.forUser(userId).require(1).plugins());
        var result = types.save(3, new NoteTypeService.Edit("故事", "creation", List.of(), false), Set.of());
        assertEquals("故事", library.detail(noteId).getNoteTypeName());
        assertEquals(List.of("user:one"), result.require(1).plugins());
        assertFalse(result.require(3).allExtensions());
        assertTrue(result.require(3).plugins().isEmpty());
        assertThrows(BizException.class, () -> types.save(3, new NoteTypeService.Edit(" 科研 ", "creation", List.of(), false), Set.of()));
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
        dto.setAiAutomatic(true);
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
    void editorFontAndSizeRoundTripTogether() {
        var dto = settings();
        for (String font : org.example.mynote.service.AccountPreferences.EDITOR_FONTS) {
            dto.setEditorFont(font);
            dto.setFontSize(24);
            profiles.updateSettings(dto);
            var saved = profiles.getProfile();
            assertEquals(font, saved.getEditorFont());
            assertEquals(24, saved.getFontSize());
        }
        dto.setFontSize(12);
        profiles.updateSettings(dto);
        assertEquals(12, profiles.getProfile().getFontSize());
        dto.setFontSize(25);
        assertThrows(BizException.class, () -> profiles.updateSettings(dto));
    }

    @Test
    void localDraftCompletionRequiresOptInAndNeverReadsASavedNote() {
        var draft = new AiCompletionDTO(null, "本机草稿", 3, "天色渐渐", "", null, 1L);
        model(userId, "quick");
        assertThrows(BizException.class, () -> ai.completion(userId, draft));
        verifyNoInteractions(client);
        var prefs = settings();
        prefs.setAiAutomatic(true);
        profiles.updateSettings(prefs);
        assertTrue(ai.status(userId).isDraftCompletion());
        when(client.complete(any(), anyList())).thenAnswer(call -> {
            java.util.List<OpenAiClient.Message> messages = call.getArgument(1);
            assertTrue(messages.get(1).getContent().contains("天色渐渐"));
            assertFalse(messages.get(1).getContent().contains("原文"));
            return "暗了下来。";
        });
        assertEquals("暗了下来。", ai.completion(userId, draft));
    }

    @Test
    void predictionUsesOnlyCurrentDraftAndRejectsUnownedNotes() {
        var draft = new AiCompletionDTO(noteId, "临时标题", 3, "还剩", "放学了", null, 4L);
        assertThrows(BizException.class, () -> ai.completion(createUser(), draft));
        model(userId, "quick");
        assertThrows(BizException.class, () -> ai.completion(userId, draft));
        verifyNoInteractions(client);
        var prefs = settings();
        prefs.setAiAutomatic(true);
        profiles.updateSettings(prefs);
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
        doReturn("天。一个更长的说明。\n后文", "一周。" + "余".repeat(61))
                .when(client).complete(any(), anyList());
        assertEquals("天。", ai.completion(userId, draft));
        assertEquals("一周。", ai.completion(userId, draft));
        doReturn("[SKIP]", "一\n二", "字".repeat(61)).when(client).complete(any(), anyList());
        for (int i = 0; i < 3; i++) assertEquals("", ai.completion(userId, draft));
        prefs.setAiAutomatic(false);
        profiles.updateSettings(prefs);
        assertThrows(BizException.class, () -> ai.completion(userId, draft));
        verify(client, times(6)).complete(any(), anyList());
        assertEquals("原文，原文", notes.findById(noteId).orElseThrow().getContent());
    }

    @Test
    void completionQuotaIsPerAccountAndExpiresInASlidingWindow() {
        var quota = new org.example.mynote.ai.CompletionQuota();
        for (int i = 0; i < 6; i++) assertTrue(quota.take(1, i * 1000));
        assertFalse(quota.take(1, 59999));
        assertTrue(quota.take(2, 59999));
        assertTrue(quota.take(1, 60000));
        assertFalse(quota.take(1, 60999));
        assertTrue(quota.take(1, 61000));
        assertTrue(quota.take(1, 125000));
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
