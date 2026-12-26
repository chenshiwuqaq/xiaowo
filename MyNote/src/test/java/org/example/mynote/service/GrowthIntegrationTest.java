package org.example.mynote.service;

import org.example.mynote.common.UserContext;
import org.example.mynote.dao.UserDAO;
import org.example.mynote.dao.WritingLogDAO;
import org.example.mynote.dto.NoteSaveDTO;
import org.example.mynote.dto.NoteUpdateDTO;
import org.example.mynote.dto.SettingsDTO;
import org.example.mynote.entity.UserDO;
import org.example.mynote.entity.WritingLogDO;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:growth;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.password=", "spring.sql.init.mode=never",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "mynote.jwt.secret=isolated-jwt-test-fixture-000000000000000",
        "mynote.crypto.aes-key=isolated-test-fixture"
})
class GrowthIntegrationTest {
    @Autowired GrowthService growth;
    @Autowired UserDAO users;
    @Autowired UserService profiles;
    @Autowired NoteService notes;
    @Autowired WritingLogDAO logs;
    @Autowired StatsService stats;
    long id;

    @BeforeEach
    void login() {
        var user = new UserDO();
        user.setAccount(UUID.randomUUID().toString());
        user.setUsername("test");
        user.setPassword("test");
        user.setAiFeatureMap("{\"toolbar\":true}");
        id = users.save(user).getId();
        UserContext.set(id);
    }

    @AfterEach
    void logout() {
        UserContext.clear();
    }

    @Test
    void historicalLogsNeverGrantXpAndDeletionsCannotDeductIt() {
        for (int delta : new int[]{2000, -5000}) {
            var log = new WritingLogDO();
            log.setUserId(id);
            log.setNoteId(0L);
            log.setLogDate(GrowthService.today());
            log.setWordDelta(delta);
            logs.save(log);
        }
        assertEquals(0, growth.current().xp());
        assertEquals(1, growth.current().level());
        var draft = new NoteSaveDTO();
        draft.setContent("字".repeat(19));
        var created = notes.create(draft);
        var update = new NoteUpdateDTO();
        update.setContent("字".repeat(20));
        assertEquals(1, notes.update(created.getId(), update).getGrowth().xp());
        notes.update(created.getId(), update);
        update.setContent("");
        notes.update(created.getId(), update);
        assertEquals(1, growth.current().xp());
        var home = stats.overview();
        assertEquals(2020, home.getTodayWords());
        assertEquals(2020L, home.getWrittenWords());
        assertEquals(2020, stats.trend(1).getTotal());
        assertEquals(2020, stats.writingCalendar(1).getDays().get(0).getWords());
        draft.setContent("字".repeat(2000));
        notes.create(draft);
        assertEquals(50, growth.current().xp());
        assertEquals(2, growth.current().level());
        growth.equip(1, null);
        var dto = new SettingsDTO();
        dto.setDailyGoal(1000);
        dto.setFontSize(16);
        dto.setAiFeatureMap("{\"writingGrowthV1\":{\"xp\":5000}}");
        profiles.updateSettings(dto);
        assertTrue(profiles.getProfile().getAiFeatureMap().contains("\"toolbar\":true"));
        assertEquals(50, growth.current().xp());
        assertFalse(profiles.getProfile().getAiFeatureMap().contains("writingGrowthV1"));
        assertFalse(growth.current().automatic());
        assertEquals(1, growth.current().equipped());
        login();
        assertEquals(0, growth.current().xp());
    }

    @Test
    void simultaneousCheckInsAndSavesOnlyCountOnce() throws Exception {
        long noteId = notes.create(new NoteSaveDTO()).getId();
        var pool = Executors.newFixedThreadPool(6);
        var ready = new CyclicBarrier(6);
        try {
            var futures = new java.util.ArrayList<Future<?>>();
            for (int i = 0; i < 6; i++) {
                boolean checkIn = i % 2 == 0;
                futures.add(pool.submit(() -> {
                    UserContext.set(id);
                    try {
                        ready.await(10, TimeUnit.SECONDS);
                        if (checkIn) growth.checkIn();
                        else {
                            var update = new NoteUpdateDTO();
                            update.setContent("字".repeat(200));
                            notes.update(noteId, update);
                        }
                        return null;
                    } finally {
                        UserContext.clear();
                    }
                }));
            }
            for (var f : futures) f.get(15, TimeUnit.SECONDS);
            assertEquals(15, growth.current().xp());
            assertEquals(1, growth.current().streak());
            assertEquals(200, growth.current().writingWords());
        } finally {
            pool.shutdownNow();
        }
    }
}
