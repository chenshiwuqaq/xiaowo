package org.example.mynote.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.example.mynote.common.BizException;
import org.example.mynote.common.ResultCode;
import org.example.mynote.common.UserContext;
import org.example.mynote.dao.UserDAO;
import org.example.mynote.vo.GrowthVO;
import org.example.mynote.vo.GrowthVO.Rank;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.function.BiConsumer;

@Service
@RequiredArgsConstructor
@Transactional
public class GrowthService {
    private final AccountPreferences account;
    private static final int WORDS_PER_XP = 20;
    private static final int DAILY_LIMIT = 50;
    private static final List<Integer> REWARDS = List.of(5, 7, 9, 11, 13, 15, 17);
    private static final List<Rank> RANKS = List.of(
            new Rank("拾字新手", 0), new Rank("摘句学徒", 50),
            new Rank("缀文书生", 150), new Rank("成章文士", 320),
            new Rank("妙笔行家", 580), new Rank("著书名家", 950),
            new Rank("翰墨大家", 1450), new Rank("文坛宗师", 2100),
            new Rank("一代文豪", 2950), new Rank("笔墨传奇", 4000));

    private final UserDAO users;
    private final ObjectMapper json;
    private final jakarta.persistence.EntityManager em;

    public static LocalDate today() {
        return LocalDate.now(ZoneId.of("Asia/Shanghai"));
    }

    // 不保存等级和解锁列表，避免与累计经验脱节。0 表示自动跟随当前等级。
    static class State {
        public long revision;
        public long xp;
        public LocalDate lastCheck;
        public int streak;
        public LocalDate writingDate;
        public int words;
        public int selected;
        public String customTitle;

        int level() {
            int level = 1;
            while (level < RANKS.size() && xp >= RANKS.get(level).threshold()) level++;
            return level;
        }

        int currentStreak(LocalDate day) {
            return day.equals(lastCheck) || day.minusDays(1).equals(lastCheck) ? streak : 0;
        }

        void checkIn(LocalDate day) {
            if (lastCheck != null && !day.isAfter(lastCheck)) return;
            streak = currentStreak(day) + 1;
            lastCheck = day;
            xp += REWARDS.get(Math.min(streak, REWARDS.size()) - 1);
        }

        void write(LocalDate day, int delta) {
            if (delta <= 0 || (writingDate != null && day.isBefore(writingDate))) return;
            int previous = day.equals(writingDate) ? words : 0;
            writingDate = day;
            words = (int) Math.min((long) previous + delta, WORDS_PER_XP * DAILY_LIMIT);
            xp += words / WORDS_PER_XP - previous / WORDS_PER_XP;
        }

        void equip(int rank, String title) {
            if (rank < 0 || rank > level()) throw new BizException("尚未解锁该头衔");
            if (title != null) {
                if (level() < RANKS.size() || rank != RANKS.size()) {
                    throw new BizException("达到 10 级后才能自定义头衔");
                }
                String name = title.strip();
                if (!name.matches("[\\p{L}\\p{N}· ]{1,8}") || !name.matches(".*[\\p{L}\\p{N}].*")) {
                    throw new BizException("头衔需含文字或数字，可用空格和间隔号，最多 8 个字");
                }
                customTitle = name;
            }
            selected = rank;
        }

        GrowthVO view(long userId, LocalDate day) {
            int level = level();
            return new GrowthVO(userId, revision, day, xp, level, RANKS, selected == 0 ? level : selected,
                    selected == 0, customTitle, day.equals(lastCheck), currentStreak(day), REWARDS,
                    day.equals(writingDate) ? words : 0, WORDS_PER_XP, DAILY_LIMIT);
        }
    }

    private State readState(ObjectNode root) {
        if (!root.hasNonNull(AccountPreferences.GROWTH)) return new State();
        try {
            return json.treeToValue(root.get(AccountPreferences.GROWTH), State.class);
        } catch (JsonProcessingException e) {
            throw new BizException("成长记录读取失败");
        }
    }

    @Transactional(readOnly = true)
    public GrowthVO current() {
        long id = UserContext.require();
        var user = users.findById(id).orElseThrow(() -> new BizException(ResultCode.NOT_FOUND));
        return readState(account.read(user.getAiFeatureMap())).view(id, today());
    }

    public GrowthVO checkIn() {
        return change(State::checkIn);
    }

    public GrowthVO equip(int rank, String title) {
        return change((state, day) -> state.equip(rank, title));
    }

    /** 与正文和书写日志共用事务，只处理本次新增字数。 */
    public GrowthVO recordWriting(int delta) {
        return recordWriting(today(), delta);
    }

    public GrowthVO recordWriting(LocalDate date, int delta) {
        return change((state, today) -> {
            if (delta <= 0 || date.isAfter(today)) return;
            var key = new SyncJournal.Day(UserContext.require(), date);
            var total = em.find(SyncJournal.Total.class, key);
            if (total == null) {
                total = new SyncJournal.Total();
                total.day = key;
                if (date.equals(state.writingDate)) {
                    total.words = state.words;
                    total.xp = Math.min(DAILY_LIMIT, state.words / WORDS_PER_XP);
                }
                em.persist(total);
            }
            total.words += delta;
            int target = (int)Math.min(DAILY_LIMIT, total.words / WORDS_PER_XP);
            state.xp += target - total.xp;
            total.xp = target;
            if (state.writingDate == null || !state.writingDate.isAfter(date)) {
                state.writingDate = date;
                state.words = (int)Math.min(DAILY_LIMIT * WORDS_PER_XP, total.words);
            }
        });
    }

    // 复用用户 JSON 的独立服务端分区。设置接口仅合并白名单字段，不能写入经验。
    // 行锁覆盖签到和多端保存，每次只持久化发生变化的状态。
    private GrowthVO change(BiConsumer<State, LocalDate> action) {
        long id = UserContext.require();
        var user = users.findLockedById(id).orElseThrow(() -> new BizException(ResultCode.NOT_FOUND));
        LocalDate day = today();
        var root = account.read(user.getAiFeatureMap());
        State state = readState(root);
        var before = json.valueToTree(state);
        action.accept(state, day);
        if (!json.valueToTree(state).equals(before)) {
            state.revision++;
            root.set(AccountPreferences.GROWTH, json.valueToTree(state));
            user.setAiFeatureMap(root.toString());
        }
        return state.view(id, day);
    }
}
