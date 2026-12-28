package org.example.mynote.service;

import jakarta.persistence.*;
import lombok.RequiredArgsConstructor;
import org.example.mynote.common.*;
import org.example.mynote.dao.*;
import org.example.mynote.entity.NoteDO;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

import java.io.Serializable;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

/** 所有写入按用户、同步状态、笔记顺序加锁。变更序号跟随业务事务提交。 */
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class SyncJournal {
    private final EntityManager em;
    private final UserDAO users;
    private final NoteDAO notes;

    @Entity @Table(name="mn_sync_state")
    public static class State {
        @Id public long userId;
        public long seq, floorSeq;
        public boolean strictMode;
        public LocalDate authorized;
    }
    @Embeddable
    @lombok.NoArgsConstructor @lombok.AllArgsConstructor @lombok.EqualsAndHashCode
    public static class Position implements Serializable {
        public long userId;
        public long seq;
    }
    @Entity(name="SyncChange") @Table(name="mn_sync_change")
    public static class Change {
        @EmbeddedId public Position position;
        public String noteUid, kind, opId;
        public long revision;
    }
    @Embeddable
    @lombok.NoArgsConstructor @lombok.AllArgsConstructor @lombok.EqualsAndHashCode
    public static class Operation implements Serializable {
        public long userId;
        public String opId;
    }
    @Entity @Table(name="mn_sync_receipt")
    public static class Receipt {
        @EmbeddedId public Operation operation;
        public String digest, noteUid, settlement, baselineDigest;
        public long serverId, revision, seq;
    }
    @Embeddable
    @lombok.NoArgsConstructor @lombok.AllArgsConstructor @lombok.EqualsAndHashCode
    public static class Day implements Serializable {
        public long userId;
        public LocalDate writeDay;
    }
    @Entity @Table(name="mn_writing_day")
    public static class Total {
        @EmbeddedId public Day day;
        public long words;
        public int xp;
    }
    @Embeddable
    @lombok.NoArgsConstructor @lombok.AllArgsConstructor @lombok.EqualsAndHashCode
    public static class EventKey implements Serializable {
        public long userId;
        public String eventId;
    }
    @Entity @Table(name="mn_writing_event")
    public static class Event {
        @EmbeddedId public EventKey key;
        public String noteUid;
        public LocalDate writeDay;
        public int words;
    }

    public State lock(long user) {
        users.findLockedById(user).orElseThrow(() -> new BizException(ResultCode.NOT_FOUND));
        State state = em.find(State.class, user, LockModeType.PESSIMISTIC_WRITE);
        if (state == null) {
            state = new State();
            state.userId = user;
            em.persist(state);
            em.flush();
        }
        return state;
    }

    public NoteDO check(long user, long id, Long baseRev) {
        var state = lock(user);
        var note = notes.findLockedByIdAndUserId(id,user);
        if (note == null) throw new BizException(ResultCode.NOT_FOUND);
        if (baseRev == null && state.strictMode) throw new BizException("请先保存草稿副本再刷新页面");
        if (baseRev != null && !Objects.equals(note.getRevision(),baseRev))
            throw new BizException(ResultCode.VERSION_CONFLICT, "笔记版本已更新，请保留草稿并比较最新版本");
        return note;
    }

    public void catalog(long user) {
        append(lock(user), null, "CATALOG");
    }

    public void changed(NoteDO note, String kind) {
        if (!"CREATE".equals(kind)) note.setRevision(Math.addExact(note.getRevision(), 1L));
        append(lock(note.getUserId()),note,kind);
    }

    public void tags(long user, List<Long> ids) {
        ids.stream().distinct().sorted().forEach(id -> {
            NoteDO n = notes.findLockedByIdAndUserId(id,user);
            if (n != null) changed(n,"UPDATE");
        });
    }

    private void append(State state, NoteDO n, String kind) {
        var change = new Change();
        change.position = new Position(state.userId, ++state.seq);
        change.kind = kind;
        if (n != null) {
            change.noteUid = n.getNoteUid();
            change.revision = n.getRevision();
        }
        em.persist(change);
    }
}
