package org.example.mynote.vo;

import java.time.LocalDate;
import java.util.List;

/** 服务端计算完整进度，前端仅展示，等级与头衔编号从 1 开始。 */
public record GrowthVO(long userId, long revision, LocalDate today, long xp, int level,
                       List<Rank> ranks, int equipped, boolean automatic, String customTitle,
                       boolean checkedIn, int streak, List<Integer> rewards,
                       int writingWords, int wordsPerXp, int dailyLimit) {
    public record Rank(String title, int threshold) {}
}
