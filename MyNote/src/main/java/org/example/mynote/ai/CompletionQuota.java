package org.example.mynote.ai;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;

/** 同账号各窗口共享，仅记录请求时间，不保存草稿。 */
public final class CompletionQuota {
    private static final int LIMIT = 6;
    private static final long WINDOW_MS = 60_000;
    private final Map<Long, ArrayDeque<Long>> starts = new HashMap<>();
    private long lastCleanup;

    public synchronized boolean take(long user, long now) {
        long cutoff = now - WINDOW_MS;
        if (lastCleanup <= cutoff) {
            starts.values().removeIf(times -> times.getLast() <= cutoff);
            lastCleanup = now;
        }
        var times = starts.computeIfAbsent(user, id -> new ArrayDeque<>());
        while (!times.isEmpty() && times.getFirst() <= cutoff) times.removeFirst();
        if (times.size() >= LIMIT) return false;
        times.addLast(now);
        return true;
    }
}
