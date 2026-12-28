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
        sync.bootstrap();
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
            assertEquals(1,((List<?>)((Map<?,?>)sync.page(0,Long.MAX_VALUE,1).getData()).get("items")).size());
        } finally {pool.shutdownNow();}
    }
}
