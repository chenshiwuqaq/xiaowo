package org.example.mynote.service;

import org.example.mynote.common.BizException;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

class GrowthTest {
    private final LocalDate start = LocalDate.of(2026, 12, 30);
    private final GrowthService.State state = new GrowthService.State();

    @Test
    void streakGrowsAcrossNewYearAndRestartsAfterGap() {
        int sum = 0;
        for (int i = 0; i < 9; i++) {
            LocalDate day = start.plusDays(i);
            assertEquals(i, state.currentStreak(day));
            state.checkIn(day);
            state.checkIn(day);
            sum += Math.min(5 + 2 * i, 17);
            assertEquals(sum, state.xp);
            assertEquals(i + 1, state.streak);
        }
        assertEquals(0, state.currentStreak(start.plusDays(10)));
        state.checkIn(start.plusDays(10));
        assertEquals(sum + 5, state.xp);
        assertEquals(1, state.streak);
    }

    @Test
    void partialSavesCapAndDayRollover() {
        state.write(start, 19);
        assertEquals(0, state.xp);
        state.write(start, -80);
        state.write(start, 1);
        assertEquals(1, state.xp);
        state.write(start, Integer.MAX_VALUE);
        state.write(start, 250);
        assertEquals(50, state.xp);
        assertEquals(0, state.view(1, start.plusDays(1)).writingWords());
        state.write(start.plusDays(1), 20);
        assertEquals(51, state.xp);
    }

    @Test
    void everyThresholdAndTitlePermission() {
        state.equip(1, null);
        var ranks = state.view(1, start).ranks();
        assertEquals(10, ranks.size());
        for (int i = 1; i < ranks.size(); i++) {
            state.xp = ranks.get(i).threshold() - 1;
            assertEquals(i, state.level());
            int locked = i + 1;
            assertThrows(BizException.class, () -> state.equip(locked, null));
            assertThrows(BizException.class, () -> state.equip(state.level(), "越级"));
            state.xp++;
            assertEquals(locked, state.level());
            assertEquals(1, state.view(1, start).equipped());
        }
        for (String invalid : new String[]{"  ", "九".repeat(9), "换\n行", "<b>", "···"}) {
            assertThrows(BizException.class, () -> state.equip(10, invalid));
        }
        state.equip(10, " 月下写书人 ");
        state.equip(2, null);
        state.equip(0, null);
        var max = state.view(1, start);
        assertEquals("月下写书人", max.customTitle());
        assertEquals(10, max.equipped());
    }
}
