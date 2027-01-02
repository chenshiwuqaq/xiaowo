package org.example.mynote.plugin.ext;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.example.mynote.common.BizException;
import org.example.mynote.plugin.PluginStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.*;

/** Called in the installation / note transaction, serialized by the mn_ext_install row. */
@Repository
@RequiredArgsConstructor
class PlatformStorage {
    private final JdbcTemplate db;
    private final ObjectMapper json;

    record Grant(String install,long release,String digest,String grantedAt) {}
    record Receipt(String digest,long note) {}

    // Production may have only migrations 10 and 11, with no DDL rights.
    // ':' cannot occur in a tool key. Never use author-controlled JS state for grants.
    private boolean dedicated() {
        return db.queryForObject("""
                SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=SCHEMA()
                AND LOWER(table_name) IN ('mn_ext_v2_install','mn_ext_v2_write')
                """,Integer.class)==2;
    }
    <T> Optional<T> read(long user,String pid,String key,Class<T> type) {
        return db.query("SELECT spec FROM mn_plugin_argument WHERE user_id=? AND plugin_id=? AND tool_key=?",
                (r,n)->{
                    try { return json.readValue(r.getString(1),type); }
                    catch (JsonProcessingException ex) { throw new BizException("无法读取插件安装记录"); }
                },user,pid,key).stream().findFirst();
    }
    void put(long user,String pid,String key,Object value) {
        try {
            db.update("""
                    INSERT INTO mn_plugin_argument(user_id,plugin_id,tool_key,spec) VALUES(?,?,?,?)
                    ON DUPLICATE KEY UPDATE spec=VALUES(spec)
                    """,user,pid,key,json.writeValueAsString(value));
        } catch (JsonProcessingException ex) { throw new BizException("无法保存插件安装记录"); }
    }

    void remove(long user,String pid,String key) {
        db.update("DELETE FROM mn_plugin_argument WHERE user_id=? AND plugin_id=? AND tool_key=?",user,pid,key);
    }
    static final String WINDOW=":v2:window";
    Set<String> windows(long user) {
        return new HashSet<>(db.queryForList("SELECT plugin_id FROM mn_plugin_argument WHERE user_id=? AND tool_key=?",String.class,user,WINDOW));
    }
    void install(long user,String pid,long release,String digest) {
        db.update("DELETE FROM mn_plugin_argument WHERE user_id=? AND plugin_id=? AND (tool_key LIKE ':v2:login:%' OR tool_key=?)",user,pid,WINDOW);
        var previous=read(user,pid,":v2",Grant.class);
        // Keep existing grants and receipts together across a later schema migration.
        if (previous.isPresent() || !dedicated()) {
            String id=previous.map(Grant::install).orElseGet(()->UUID.randomUUID().toString());
            put(user,pid,":v2",new Grant(id,release,digest,Instant.now().toString()));
        } else {
            db.update("""
                    INSERT INTO mn_ext_v2_install(install_id,user_id,plugin_id,release_id,digest) VALUES(?,?,?,?,?)
                    ON DUPLICATE KEY UPDATE release_id=VALUES(release_id),digest=VALUES(digest),granted_at=CURRENT_TIMESTAMP(3)
                    """,UUID.randomUUID().toString(),user,pid,release,digest);
        }
    }
    void clear(long user,String pid) {
        db.update("DELETE FROM mn_plugin_argument WHERE user_id=? AND plugin_id=? AND tool_key LIKE ':v2%'",user,pid);
        if (dedicated()) db.update("DELETE FROM mn_ext_v2_install WHERE user_id=? AND plugin_id=?",user,pid);
    }
    PlatformAccess.Host resolve(long user,ExtensionStore.Installed item,String login) {
        long id=item.id();
        String digest=item.manifest().platform().digest();
        long author=db.queryForObject("SELECT author_id FROM mn_ext_release WHERE id=?",Long.class,id);
        String pid=PluginStore.extension(author,item.manifest().id());
        var previous=read(user,pid,":v2",Grant.class);
        if (previous.isPresent()) {
            var grant=previous.get();
            if (grant.release()!=id || !digest.equals(grant.digest())) throw ExtensionStore.missing();
            return new PlatformAccess.Host(item,grant.install(),pid,login,grant.grantedAt(),true);
        }
        if (!dedicated()) throw ExtensionStore.missing();
        return db.query("SELECT install_id,granted_at FROM mn_ext_v2_install WHERE user_id=? AND plugin_id=? AND release_id=? AND digest=?",
                (r,n)->new PlatformAccess.Host(item,r.getString(1),pid,login,r.getString(2),false),
                user,pid,id,digest).stream().findFirst().orElseThrow(ExtensionStore::missing);
    }

    private static String sourceKey(String digest) {
        return ":v2:src:"+Base64.getUrlEncoder().withoutPadding().encodeToString(HexFormat.of().parseHex(digest));
    }
    Optional<Receipt> receipt(long user,PlatformAccess.Host h,UUID operation) {
        if (h.compatibility()) return read(user,h.pid(),":v2:op:"+operation,Receipt.class);
        return db.query("SELECT request_digest,note_id FROM mn_ext_v2_write WHERE install_id=? AND operation_id=?",
                (r,n)->new Receipt(r.getString(1),r.getLong(2)),h.install(),operation.toString()).stream().findFirst();
    }
    Optional<Long> previous(long user,PlatformAccess.Host h,String source) {
        if (h.compatibility()) return read(user,h.pid(),sourceKey(source),Long.class);
        return db.query("SELECT note_id FROM mn_ext_v2_write WHERE install_id=? AND source_digest=? ORDER BY created_at DESC LIMIT 1",
                (r,n)->r.getLong(1),h.install(),source).stream().findFirst();
    }
    void remember(long user,PlatformAccess.Host h,UUID operation,String digest,String source,long note) {
        if (h.compatibility()) {
            put(user,h.pid(),":v2:op:"+operation,new Receipt(digest,note));
            put(user,h.pid(),sourceKey(source),note);
        } else {
            db.update("INSERT INTO mn_ext_v2_write(install_id,operation_id,request_digest,source_digest,note_id) VALUES(?,?,?,?,?)",
                    h.install(),operation.toString(),digest,source,note);
        }
    }
}
