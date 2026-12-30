package org.example.mynote.service;

import org.example.mynote.common.*;
import org.example.mynote.dao.UserDAO;
import org.example.mynote.entity.UserDO;
import org.example.mynote.dto.NoteUpdateDTO;
import org.example.mynote.controller.SyncController;
import org.example.mynote.controller.SyncController.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

@SpringBootTest(properties = {
        "mynote.upload.dir=target/sync-test-images",
        "spring.datasource.url=${XW_TEST_URL:jdbc:h2:mem:sync;MODE=MySQL;DB_CLOSE_DELAY=-1}",
        "spring.datasource.driver-class-name=${XW_TEST_DRIVER:org.h2.Driver}",
        "spring.datasource.password=${XW_TEST_PASSWORD:}", "spring.datasource.username=${XW_TEST_USER:sa}", "spring.sql.init.mode=never",
        "spring.jpa.properties.hibernate.dialect=${XW_TEST_DIALECT:org.hibernate.dialect.H2Dialect}",
        "spring.jpa.hibernate.ddl-auto=${XW_TEST_SCHEMA:create-drop}",
        "mynote.jwt.secret=isolated-jwt-test-fixture-000000000000000",
        "mynote.crypto.aes-key=isolated-test-fixture"
})
class SyncIntegrationTest {
    @Autowired org.example.mynote.controller.SyncAssetController assets;
    @Autowired SyncController sync;
    @Autowired UserDAO users;
    @Autowired NoteService notes;
    @Autowired SyncJournal journal;
    @Autowired TransactionTemplate tx;
    @Autowired GrowthService growth;
    @Autowired org.springframework.jdbc.core.JdbcTemplate db;
    long id;
    UUID uid=UUID.randomUUID();
    UUID device=UUID.randomUUID();
    @BeforeEach void start() {
        db.execute("CREATE TABLE IF NOT EXISTS mn_plugin_result(user_id BIGINT, note_id BIGINT)");
        var u=new UserDO();
        u.setAccount(UUID.randomUUID().toString());
        u.setUsername("test"); u.setPassword("test");
        u.setCreateTime(java.time.LocalDateTime.now());
        u.setUpdateTime(u.getCreateTime());
        u.setStatus(1); u.setDailyGoal(1000); u.setFontSize(16);
        id=users.save(u).getId();
        UserContext.set(id);
        sync.bootstrap(false);
        tx.executeWithoutResult(t -> {
            var state=journal.lock(id);
            state.strictMode=true;
            state.authorized=GrowthService.today().minusDays(3);
        });
    }
    @AfterEach void end(){UserContext.clear();}
    Push create(String content) {
        return new Push(UUID.randomUUID(),uid,"CREATE","0","1",
            new Fields("实验",content,"0",1,List.of(),false,false),List.of());
    }
    Reply send(Push p){return sync.push(new Batch(device,List.of(p))).getData().get(0);}
    @Test void discontinuousEvidenceDoesNotBlockNote() {
        var p=create("合并后的稿件");
        var day=GrowthService.today();
        var request=new Push(p.opId(),uid,"CREATE","0","1",p.fields(),List.of(
            new Edit(UUID.randomUUID(),day.minusDays(1),"edit","","离线写作"),
            new Edit(UUID.randomUUID(),day,"edit","网页已变化",p.fields().content())));
        var reply=send(request);
        assertEquals("APPLIED",reply.status());
        assertEquals("PENDING",reply.settlement());
        assertEquals(0,growth.current().xp());
    }
    @Test void settlementReplayChecksOriginalOperationAndDoesNotChangeHistory() {
        var first=send(create("原文"));
        long key=Long.parseLong(first.serverId());
        var day=GrowthService.today().minusDays(1);
        tx.executeWithoutResult(t -> journal.lock(id).authorized=GrowthService.today());
        var body="原文"+"字".repeat(40);
        var request=new Push(UUID.randomUUID(),uid,"UPDATE","1","2",create(body).fields(),
                List.of(new Edit(UUID.randomUUID(),day,"edit","原文",body)));
        assertEquals("PENDING",send(request).settlement());
        for (int i=0;i<3;i++) assertEquals("PENDING",send(request).settlement());
        assertEquals(1,notes.history(key).size());
        assertEquals(0,growth.current().xp());
        var changed=new Push(request.opId(),uid,"UPDATE","1","2",create("替换").fields(),request.events());
        assertThrows(BizException.class,()->sync.retrySettlement(changed));
        // Simulate reconciliation of an incorrectly recorded authorization day.
        tx.executeWithoutResult(t -> journal.lock(id).authorized=day);
        for (int i=0;i<3;i++) assertEquals("CONFIRMED",sync.retrySettlement(request).getData().settlement());
        assertEquals("CONFIRMED",send(request).settlement());
        assertEquals(2,growth.current().xp());
        assertEquals("2",notes.detail(key).getRevision());
        assertEquals(1,notes.history(key).size());
    }

    @Autowired NoteShares shares;
    @Autowired org.springframework.web.context.WebApplicationContext web;

    @Test void shareRequiresConsentAndEndsOnRevokeOrTrash() throws Exception {
        long note = Long.parseLong(send(create("读者可见")).serverId());
        assertEquals("", shares.link(note, false));
        String key = shares.link(note, true);
        assertEquals(key, shares.link(note, true));
        assertTrue(notes.detail(note).isShared());
        UserContext.clear();
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(web).build();
        mvc.perform(post("/api/shared-note").contentType("application/json").content("{\"key\":\"" + key + "\"}"))
                .andExpect(jsonPath("$.data.content").value("读者可见"))
                .andExpect(jsonPath("$.data.userId").doesNotExist())
                .andExpect(jsonPath("$.data.tags").doesNotExist());
        mvc.perform(post("/api/note/{id}/share", note)).andExpect(jsonPath("$.code").value(401));
        assertEquals(new NoteShares.Article("实验", "读者可见"), shares.read(key));
        assertThrows(BizException.class, () -> shares.read(note + "." + "0".repeat(64)));
        assertThrows(BizException.class, () -> shares.read("../"));
        UserContext.set(id + 100);
        assertThrows(BizException.class, () -> shares.link(note, false));
        assertThrows(BizException.class, () -> shares.link(note, true));
        assertThrows(BizException.class, () -> shares.revoke(note));
        UserContext.set(id);
        shares.revoke(note);
        assertFalse(notes.detail(note).isShared());
        assertThrows(BizException.class, () -> shares.read(key));
        String next = shares.link(note, true);
        assertNotEquals(key, next);
        notes.delete(note, 1L);
        assertThrows(BizException.class, () -> shares.read(next));
        assertThrows(BizException.class, () -> shares.link(note, true));
        notes.restore(note, 2L);
        assertThrows(BizException.class, () -> shares.read(next));
    }

    @Autowired FolderService folders;
    @Test void historyOwnershipAndVersionedErase() {
        Long key=Long.valueOf(send(create("历史原稿")).serverId());
        var update=new Push(UUID.randomUUID(),uid,"UPDATE","1","2",create("新稿").fields(),List.of());
        assertEquals("APPLIED",send(update).status());
        long historyId=notes.history(key).get(0).getId();
        assertEquals("历史原稿",((Map<?,?>)sync.previewHistory(uid,historyId).getData()).get("content"));
        assertThrows(BizException.class,()->sync.previewHistory(UUID.randomUUID(),historyId));
        UserContext.set(id+12345);
        assertThrows(BizException.class,()->sync.previewHistory(uid,historyId));
        UserContext.set(id);
        assertThrows(BizException.class,()->sync.restoreHistory(uid,historyId,1));
        assertEquals("新稿",notes.detail(key).getContent());
        sync.restoreHistory(uid,historyId,2);
        assertEquals("历史原稿",notes.detail(key).getContent());
        assertEquals(2,notes.history(key).size());
        assertThrows(BizException.class,()->sync.erase(uid,3));
        notes.delete(key,3L);
        assertThrows(BizException.class,()->sync.erase(uid,3));
        sync.erase(uid,4);
        assertEquals("DELETED",((Map<?,?>)sync.get(uid).getData()).get("status"));
    }
    @Test void folderCycleAndUnfiling() {
        var req=new org.example.mynote.dto.FolderSaveDTO();
        req.setName("实验");
        Long parent=folders.create(req).getId();
        req.setName("薄荷");req.setParentId(parent);
        Long child=folders.create(req).getId();
        var move=new org.example.mynote.dto.FolderMoveDTO();
        move.setId(parent);move.setParentId(child);
        assertThrows(BizException.class,()->folders.move(move));
        var f=new Fields("实验","记录",child.toString(),1,List.of(),false,false);
        var result=send(new Push(UUID.randomUUID(),uid,"CREATE","0","1",f,List.of()));
        assertEquals("APPLIED",result.status());
        folders.delete(parent);
        var n=(Snapshot)sync.get(uid).getData();
        assertEquals("0",n.fields().folderId());
        assertEquals("2",n.revision());
    }
    @Autowired AiService ai;
    @Test void staleWebActionsAndDesktopMetadata() {
        var initial=send(create("原文"));
        Long key=Long.valueOf(initial.serverId());
        var f=new Fields("实验","改写","0",2,List.of("薄荷"),true,false);
        var update=new Push(UUID.randomUUID(),uid,"UPDATE","1","2",f,List.of());
        assertEquals("APPLIED",send(update).status());
        for (int i=0;i<3;i++) assertEquals("DUPLICATE",send(update).status());
        var snapshot=(Snapshot)sync.get(uid).getData();
        assertEquals(f,snapshot.fields());
        var move=new org.example.mynote.dto.BatchMoveDTO();
        move.setIds(List.of(key));move.setRevisions(Map.of(key,1L));move.setFolderId(0L);
        assertThrows(BizException.class,()->notes.batchMove(move));
        var trash=new org.example.mynote.dto.BatchIdsDTO();
        trash.setIds(List.of(key));trash.setRevisions(Map.of(key,1L));
        assertThrows(BizException.class,()->notes.batchTrash(trash));
        var history=notes.history(key);
        assertEquals(1,history.size());
        assertThrows(BizException.class,()->notes.restoreHistory(history.get(0).getId(),1L));
        var rewrite=new org.example.mynote.dto.AiApplyDTO();
        rewrite.setNoteId(key);rewrite.setBaseRev(1L);rewrite.setOriginal("改写");rewrite.setRevised("旧");
        assertThrows(BizException.class,()->ai.applyRewrite(id,rewrite));
        assertEquals(snapshot,sync.get(uid).getData());
        var deleted=new Fields("实验","改写","0",2,List.of("薄荷"),true,true);
        var removed=send(new Push(UUID.randomUUID(),uid,"TRASH","2","3",deleted,List.of()));
        assertEquals("APPLIED",removed.status());
        assertEquals(deleted,((Snapshot)sync.get(uid).getData()).fields());
        assertEquals("0",((Map<?,?>)sync.bootstrap(false).getData()).get("maxId"));
        assertEquals(""+key,((Map<?,?>)sync.bootstrap(true).getData()).get("maxId"));
        assertEquals(List.of(),((Map<?,?>)sync.page(0,key,10,false).getData()).get("items"));
        assertEquals(List.of(sync.get(uid).getData()),((Map<?,?>)sync.page(0,key,10,true).getData()).get("items"));
        assertEquals("APPLIED",send(new Push(UUID.randomUUID(),uid,"RESTORE",removed.revision(),"4",f,List.of())).status());
        assertEquals(f,((Snapshot)sync.get(uid).getData()).fields());
    }
    @Autowired UserService profiles;

    @Test void profileRaceDoesNotOverwriteNewSettings() {
        var before=profiles.getProfile();
        var settings=new org.example.mynote.dto.SettingsDTO();
        settings.setExpectedVersion(before.getProfileVersion());
        settings.setWeatherCity("杭州");
        settings.setDailyGoal(0);
        settings.setThemeColor("#C06A46");
        settings.setThemeMode("dark");
        settings.setNoteBg("grid");
        settings.setFontSize(18);
        var saved=profiles.updateSettings(settings);
        assertNotEquals(before.getProfileVersion(),saved.getProfileVersion());
        settings.setFontSize(12);
        assertThrows(BizException.class,()->profiles.updateSettings(settings));
        var profile=new org.example.mynote.dto.ProfileUpdateDTO();
        profile.setExpectedVersion(before.getProfileVersion());
        profile.setUsername("旧昵称");
        assertThrows(BizException.class,()->profiles.updateProfile(profile));
        assertEquals(18,profiles.getProfile().getFontSize());
        assertEquals(before.getUsername(),profiles.getProfile().getUsername());
    }

    @Test void twoDevicesUseOneDailyLimit() {
        var day=GrowthService.today();
        for (String body : List.of("甲".repeat(600),"乙".repeat(600))) {
            uid=UUID.randomUUID();
            device=UUID.randomUUID();
            var p=create(body);
            var write=new Push(p.opId(),uid,"CREATE","0","1",p.fields(),
                List.of(new Edit(UUID.randomUUID(),day,"edit","",body)));
            assertEquals("APPLIED",send(write).status());
            assertEquals("DUPLICATE",send(write).status());
        }
        assertEquals(50,growth.current().xp());
        var empty=new Fields("实验","","0",1,List.of(),false,false);
        var erase=new Push(UUID.randomUUID(),uid,"UPDATE","1","2",empty,
                List.of(new Edit(UUID.randomUUID(),day,"edit","乙".repeat(600),"")));
        assertEquals("APPLIED",send(erase).status());
        assertEquals(50,growth.current().xp());
        var checked=growth.checkIn();
        assertEquals(checked.xp(),growth.checkIn().xp());
    }
    @Test void receiptAndLateDays() {
        var mon=GrowthService.today().minusDays(2);
        growth.recordWriting(mon,980);
        var p=create("字".repeat(140));
        var edit=new Push(p.opId(),uid,"CREATE","0","1",p.fields(),List.of(
            new Edit(UUID.randomUUID(),mon,"edit","","字".repeat(80)),
            new Edit(UUID.randomUUID(),mon.plusDays(1),"edit","字".repeat(80),p.fields().content())));
        var first=send(edit);
        assertEquals("APPLIED",first.status());
        assertEquals("DUPLICATE",send(edit).status());
        assertEquals("INVALID",send(p).status());
        assertEquals(53,growth.current().xp());
        assertEquals("CONFLICT",send(create("其他")).status());
        var n=notes.detail(Long.valueOf(first.serverId()));
        assertEquals("1",n.getRevision());
        assertEquals(uid.toString(),n.getNoteUid());
        var update=new NoteUpdateDTO();
        assertThrows(BizException.class,()->notes.update(n.getId(),update));
        update.setBaseRev(1L);update.setContent("新稿");
        assertEquals("2",notes.update(n.getId(),update).getRevision());
        assertThrows(BizException.class,()->notes.update(n.getId(),update));
        notes.delete(n.getId(),2L);
        notes.permanent(n.getId(),3L);
        assertEquals("DELETED",send(create("旧稿")).status());
        assertEquals("4",((Map<?,?>)sync.changes(0,100).getData()).get("nextCursor"));
    }
    @Test void ownedAssetOnly() throws Exception {
        var file=new org.springframework.mock.web.MockMultipartFile("file","example.png","image/png",
            Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9Y9ZlqYAAAAASUVORK5CYII="));
        var uploaded=assets.upload(uid,file).getData();
        assertEquals(uploaded,assets.upload(uid,file).getData());
        assertEquals(List.of(uploaded),assets.list("").getData());
        assertArrayEquals(file.getBytes(),assets.download(uid).getBody());
        UserContext.set(id+10000);
        assertThrows(BizException.class,()->assets.download(uid));
    }
    @Test void simultaneousReplay() throws Exception {
        Push p=create("同一操作");
        var pool=Executors.newFixedThreadPool(3);
        try {
            Callable<String> task=()->{UserContext.set(id);try{return send(p).status();}finally{UserContext.clear();}};
            var replies=pool.invokeAll(List.of(task,task,task));
            List<String> statuses=new ArrayList<>();
            for(var f:replies)statuses.add(f.get(20,TimeUnit.SECONDS));
            Collections.sort(statuses);
            assertEquals(List.of("APPLIED","DUPLICATE","DUPLICATE"),statuses);
            assertEquals(1,notes.list(null,null,null).size());
            assertEquals(1,((List<?>)((Map<?,?>)sync.page(0,Long.MAX_VALUE,1,false).getData()).get("items")).size());
        } finally {pool.shutdownNow();}
    }
}
