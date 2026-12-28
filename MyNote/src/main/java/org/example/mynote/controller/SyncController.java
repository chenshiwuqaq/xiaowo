package org.example.mynote.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jakarta.validation.Validator;
import jakarta.validation.constraints.*;
import lombok.RequiredArgsConstructor;
import org.example.mynote.common.*;
import org.example.mynote.dao.*;
import org.example.mynote.dto.*;
import org.example.mynote.entity.*;
import org.example.mynote.service.*;
import org.example.mynote.service.SyncJournal.*;
import org.example.mynote.util.WordCountUtil;
import org.example.mynote.vo.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;

import java.security.MessageDigest;
import java.time.*;
import java.util.*;

@RestController
@RequestMapping("/api/sync/v1")
@RequiredArgsConstructor
public class SyncController {
    private final SyncJournal journal;
    private final NoteService notes;
    private final NoteDAO rows;
    private final NoteHistoryDAO history;
    private final EntityManager em;
    private final FolderService folders;
    private final NoteTypeService types;
    private final TagService tags;
    private final GrowthService growth;
    private final WritingLogDAO logs;
    private final Validator validator;
    private final TransactionTemplate transactions;
    private final ObjectMapper json;

    public record Fields(@NotNull @Size(max=200) String title, @NotNull @Size(max=16777216) String content,
                         @NotNull @Pattern(regexp="[0-9]{1,19}") String folderId, @Min(1) @Max(255) int noteType,
                         @NotNull @Size(max=20) List<@NotBlank @Size(max=50) String> tagNames,
                         boolean top, boolean deleted) {}
    public record Edit(UUID eventId, LocalDate day, String source, String before, String after) {}
    public record Push(@NotNull UUID opId, @NotNull UUID noteUid, @NotNull String kind,
                       @NotNull @Pattern(regexp="[0-9]{1,19}") String baseRev, String localRev,
                       @NotNull @jakarta.validation.Valid Fields fields, @Size(max=366) List<Edit> events) {}
    public record Batch(UUID deviceId, List<Push> operations) {}
    public record Snapshot(String noteUid, String serverId, String revision, Fields fields) {}
    public record Reply(UUID opId, String status, String serverId, String revision, String seq, String settlement) {
        Reply(UUID opId, String status, String serverId, String revision, String seq) {
            this(opId,status,serverId,revision,seq,null);
        }
    }

    private String digest(Object value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(encode(value))); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    // Only a previously committed, identical operation can be reconsidered.
    // This endpoint never calls create, update or history snapshotting.
    @PostMapping("/settle")
    @Transactional
    public Result<Reply> retrySettlement(@RequestBody Push item) {
        long user=UserContext.require();
        State state=journal.lock(user);
        if (!state.strictMode || state.authorized==null || item.opId==null)
            throw new BizException(ResultCode.PARAM_ERROR);
        Receipt receipt=em.find(Receipt.class,new Operation(user,item.opId.toString()));
        if (receipt==null || !receipt.digest.equals(digest(item))) throw new BizException(ResultCode.NOT_FOUND);
        if ("PENDING".equals(receipt.settlement)) {
            NoteDO n=rows.findFirstByNoteUidAndUserId(receipt.noteUid,user);
            if (n!=null) receipt.settlement=settle(state,n,receipt.baselineDigest,item);
        }
        return Result.ok(new Reply(item.opId,"DUPLICATE",""+receipt.serverId,""+receipt.revision,""+receipt.seq,receipt.settlement));
    }

    private Snapshot snapshot(NoteDO n) {
        var d = notes.detail(n.getId());
        var f = new Fields(d.getTitle(),Objects.toString(d.getContent(),""),String.valueOf(d.getFolderId()),
                d.getNoteType(),d.getTags().stream().map(TagVO::getName).toList(),
                Boolean.TRUE.equals(d.getTop()),Boolean.TRUE.equals(n.getDeleted()));
        return new Snapshot(n.getNoteUid(),n.getId().toString(),n.getRevision().toString(),f);
    }

    @GetMapping("/bootstrap")
    @Transactional
    public Result<?> bootstrap(@RequestParam(value="includeTrash",defaultValue="false") boolean includeTrash) {
        long user = UserContext.require();
        State s = journal.lock(user);
        if (s.authorized == null) s.authorized = GrowthService.today();
        var stats = em.createQuery("select coalesce(max(n.id),0),count(n) from NoteDO n where n.userId=:u"+(includeTrash ? "" : " and n.deleted=false"),
                Object[].class).setParameter("u",user).getSingleResult();
        return Result.ok(Map.of("protocol",1,"userId",""+user,"cursor",""+s.seq,"maxId",""+stats[0],
                "total",stats[1],"folders",folders.tree(),"types",types.forUser(user),"tags",tags.list(),
                "serverTime",Instant.now().toString(),"writable",s.strictMode));
    }

    @GetMapping("/notes")
    @Transactional(readOnly=true)
    public Result<?> page(@RequestParam("afterId") long after, @RequestParam("maxId") long max,
                          @RequestParam(value="limit",defaultValue="50") int limit,
                          @RequestParam(value="includeTrash",defaultValue="false") boolean includeTrash) {
        int size = Math.min(100,Math.max(1,limit));
        var result = em.createQuery("select n.id from NoteDO n where n.userId=:u and n.id>:a and n.id<=:b"+(includeTrash ? "" : " and n.deleted=false")+" order by n.id",Long.class)
                .setParameter("u",UserContext.require()).setParameter("a",after).setParameter("b",max)
                .setMaxResults(size+1).getResultList();
        List<Snapshot> data = new ArrayList<>();
        int bytes = 0;
        for (long id : result) {
            if (data.size()==size) break;
            var n = snapshot(rows.findFirstByIdAndUserId(id,UserContext.require()));
            int length = encode(n).length;
            if (!data.isEmpty() && bytes+length>4*1024*1024) break;
            data.add(n);
            bytes += length;
        }
        return Result.ok(Map.of("items",data,"hasMore",result.size()>data.size(),
                "afterId",data.isEmpty()?""+after:data.get(data.size()-1).serverId));
    }

    @GetMapping("/changes")
    @Transactional(readOnly=true)
    public Result<?> changes(@RequestParam("after") long after,@RequestParam(value="limit",defaultValue="100") int limit) {
        long user = UserContext.require();
        State state = em.find(State.class,user);
        if (state==null || after<state.floorSeq || after>state.seq) return Result.ok(Map.of("status","RESET_REQUIRED"));
        List<Map<String,String>> result = new ArrayList<>();
        var events = em.createQuery("select e from SyncChange e where e.position.userId=:u and e.position.seq>:a order by e.position.seq",Change.class)
                .setParameter("u",user).setParameter("a",after).setMaxResults(Math.max(1,Math.min(200,limit))).getResultList();
        long next = after;
        for (Change e:events) {
            next=e.position.seq;
            result.add(Map.of("seq",""+next,"noteUid",Objects.toString(e.noteUid,""),"revision",""+e.revision,
                    "kind",e.kind,"opId",Objects.toString(e.opId,"")));
        }
        return Result.ok(Map.of("items",result,"nextCursor",""+next,"hasMore",next<state.seq));
    }

    private boolean removed(long user,String uid) {
        return !em.createQuery("select c from SyncChange c where c.position.userId=:u and c.noteUid=:n and c.kind='DELETED'",Change.class)
                .setParameter("u",user).setParameter("n",uid).setMaxResults(1).getResultList().isEmpty();
    }

    @GetMapping("/notes/{uid}")
    @Transactional(readOnly=true)
    public Result<?> get(@PathVariable("uid") UUID uid) {
        long user = UserContext.require();
        var n = rows.findFirstByNoteUidAndUserId(uid.toString(),user);
        if (n!=null) return Result.ok(snapshot(n));
        if (removed(user,uid.toString())) return Result.ok(Map.of("status","DELETED"));
        throw new BizException(ResultCode.NOT_FOUND);
    }

    private NoteHistoryDO historyRow(UUID uid, long historyId) {
        long user=UserContext.require();
        var note=rows.findFirstByNoteUidAndUserId(uid.toString(),user);
        var row=history.findFirstByIdAndUserId(historyId,user);
        if (note==null || row==null || !note.getId().equals(row.getNoteId()))
            throw new BizException(ResultCode.NOT_FOUND);
        return row;
    }

    @GetMapping("/notes/{uid}/history/{id}")
    @Transactional(readOnly=true)
    public Result<?> previewHistory(@PathVariable("uid") UUID uid, @PathVariable("id") long id) {
        var row=historyRow(uid,id);
        return Result.ok(Map.of("title",Objects.toString(row.getTitle(),""),
                "content",Objects.toString(row.getContent(),"")));
    }

    @PutMapping("/notes/{uid}/history/{id}")
    @Transactional
    public Result<Void> restoreHistory(@PathVariable("uid") UUID uid, @PathVariable("id") long id,
                                       @RequestParam("baseRev") long baseRev) {
        long user=UserContext.require();
        if (!journal.lock(user).strictMode) throw new BizException("未开放同步写入");
        var row=historyRow(uid,id);
        if (Boolean.TRUE.equals(journal.check(user,row.getNoteId(),baseRev).getDeleted()))
            throw new BizException("请先还原回收站笔记");
        notes.restoreHistory(id,baseRev);
        return Result.ok();
    }

    @DeleteMapping("/notes/{uid}")
    @Transactional
    public Result<Void> erase(@PathVariable("uid") UUID uid, @RequestParam("baseRev") long baseRev) {
        long user=UserContext.require();
        if (!journal.lock(user).strictMode) throw new BizException("未开放同步写入");
        var n=rows.findFirstByNoteUidAndUserId(uid.toString(),user);
        if (n==null) throw new BizException(ResultCode.NOT_FOUND);
        notes.permanent(n.getId(),baseRev);
        return Result.ok();
    }

    private byte[] encode(Object value) {
        try { return json.writeValueAsBytes(value); }
        catch (Exception e) { throw new IllegalArgumentException("无法编码"); }
    }

    @PostMapping("/push")
    public Result<List<Reply>> push(@RequestBody Batch batch) {
        if (batch.deviceId==null || batch.operations==null || batch.operations.size()>50)
            throw new BizException(ResultCode.PARAM_ERROR);
        long user = UserContext.require();
        List<Reply> replies = new ArrayList<>();
        for (var item:batch.operations) {
            try {
                replies.add(transactions.execute(tx -> apply(user,item)));
            } catch (BizException | IllegalArgumentException | org.springframework.dao.DataIntegrityViolationException e) {
                replies.add(new Reply(item==null?null:item.opId,"INVALID",null,null,null));
            } catch (RuntimeException e) {
                replies.add(new Reply(item==null?null:item.opId,"RETRYABLE",null,null,null));
            }
        }
        return Result.ok(replies);
    }

    private Reply apply(long user, Push item) {
        if (item==null || !validator.validate(item).isEmpty()) throw new BizException(ResultCode.PARAM_ERROR);
        State state=journal.lock(user);
        if (!state.strictMode || state.authorized==null) throw new BizException("未开放同步写入");
        var key=new Operation(user,item.opId.toString());
        String hash=digest(item);
        Receipt seen=em.find(Receipt.class,key);
        if (seen!=null) {
            if (!seen.digest.equals(hash)) throw new BizException("操作标识重复使用");
            return new Reply(item.opId,"DUPLICATE",""+seen.serverId,""+seen.revision,""+seen.seq,seen.settlement);
        }
        String uid=item.noteUid.toString();
        NoteDO n=rows.findFirstByNoteUidAndUserId(uid,user);
        long base=Long.parseLong(item.baseRev);
        if (n==null && removed(user,uid)) return new Reply(item.opId,"DELETED",null,null,null);
        if (n==null && base!=0) throw new BizException(ResultCode.NOT_FOUND);
        if (n!=null && n.getRevision()!=base) return new Reply(item.opId,"CONFLICT",n.getId().toString(),n.getRevision().toString(),null);
        Fields f=item.fields;
        String previous=n==null?"":Objects.toString(n.getContent(),"");
        if (n==null) {
            if (!"CREATE".equals(item.kind)) throw new BizException(ResultCode.PARAM_ERROR);
            var d=new NoteSaveDTO();
            d.setSyncUid(uid);
            d.setTitle(f.title); d.setContent(f.content); d.setFolderId(Long.valueOf(f.folderId));
            d.setNoteType(f.noteType); d.setTagNames(f.tagNames);
            n=rows.findFirstByIdAndUserId(notes.create(d).getId(),user);
        } else {
            if (!Set.of("UPDATE","TRASH","RESTORE").contains(item.kind)) throw new BizException(ResultCode.PARAM_ERROR);
            if (Boolean.TRUE.equals(n.getDeleted())) {
                if (f.deleted || !"RESTORE".equals(item.kind)) throw new BizException("笔记在回收站");
                notes.restore(n.getId(),base);
            }
            var d=new NoteUpdateDTO();
            d.setSyncUid(uid); d.setBaseRev(n.getRevision()); d.setSnapshot(true);
            d.setTitle(f.title); d.setContent(f.content); d.setFolderId(Long.valueOf(f.folderId));
            d.setNoteType(f.noteType); d.setTagNames(f.tagNames);
            notes.update(n.getId(),d);
        }
        n.setTop(f.top);
        if (f.deleted) notes.delete(n.getId(),n.getRevision());
        var receipt=new Receipt();
        receipt.baselineDigest=digest(previous);
        receipt.settlement=settle(state,n,receipt.baselineDigest,item);
        receipt.operation=key; receipt.digest=hash; receipt.noteUid=uid;
        receipt.serverId=n.getId(); receipt.revision=n.getRevision(); receipt.seq=state.seq;
        em.find(Change.class,new Position(user,state.seq)).opId=key.opId;
        em.persist(receipt);
        return new Reply(item.opId,"APPLIED",""+n.getId(),""+n.getRevision(),""+state.seq,receipt.settlement);
    }

    private String settle(State state, NoteDO n, String baselineDigest, Push p) {
        if (p.events==null || p.events.isEmpty()) return "CONFIRMED";
        String previous=p.events.get(0)==null?null:p.events.get(0).before;
        if (previous==null || !digest(previous).equals(baselineDigest)) return "PENDING";
        LocalDate day=state.authorized;
        String text=previous;
        Set<UUID> ids=new HashSet<>();
        for (Edit e:p.events) {
            if (e==null || e.eventId==null || !ids.add(e.eventId) || e.day==null || e.day.isBefore(day)
                    || e.day.isAfter(GrowthService.today()) || !text.equals(e.before) || e.after==null
                    || em.find(Event.class,new EventKey(state.userId,e.eventId.toString()))!=null) return "PENDING";
            text=e.after;
            day=e.day;
        }
        if (!text.equals(p.fields.content)) return "PENDING";
        int remaining=Math.max(0,WordCountUtil.count(text)-WordCountUtil.count(previous));
        for (Edit e:p.events) {
            int delta=Math.min(remaining,Math.max(0,WordCountUtil.count(e.after)-WordCountUtil.count(e.before)));
            remaining-=delta;
            var event=new Event();
            event.key=new EventKey(state.userId,e.eventId.toString());
            event.noteUid=n.getNoteUid(); event.writeDay=e.day;
            event.words="edit".equals(e.source)?delta:0;
            em.persist(event);
            if (event.words>0) {
                growth.recordWriting(e.day,delta);
                var log=new WritingLogDO();
                log.setNoteId(n.getId()); log.setUserId(state.userId);
                log.setLogDate(e.day); log.setWordDelta(delta); log.setCreateTime(LocalDateTime.now());
                logs.save(log);
            }
        }
        return "CONFIRMED";
    }
}
