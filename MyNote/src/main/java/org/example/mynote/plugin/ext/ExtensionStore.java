package org.example.mynote.plugin.ext;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.*;
import lombok.RequiredArgsConstructor;
import org.example.mynote.common.BizException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;

@Repository
@RequiredArgsConstructor
public class ExtensionStore {
    public record Listing(long id, long authorId, boolean mine, boolean published, boolean installed,
                          Manifest manifest, LocalDateTime createdAt) {}
    public record Installed(long id, Manifest manifest, String source, JsonNode state, long revision) {}
    public record Log(String tool, String status, LocalDateTime createdAt) {}
    private final JdbcTemplate db;
    private final ObjectMapper json;

    String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException e) { throw new BizException("无法保存插件数据"); }
    }

    <T> T decode(String value, Class<T> type) {
        try { return json.readValue(value, type); }
        catch (JsonProcessingException e) { throw new BizException("插件数据格式错误"); }
    }

    void create(long user, Manifest m, String source) {
        try {
            db.update("INSERT INTO mn_ext_release(author_id,plugin_key,version,manifest,source) VALUES(?,?,?,?,?)",
                    user,m.id(),m.version(),encode(m),source);
        } catch (DuplicateKeyException ex) { throw new BizException("版本已存在，请提升版本号"); }
    }

    private static final String VISIBLE = """
            FROM mn_ext_release r LEFT JOIN mn_ext_install i ON i.release_id=r.id AND i.user_id=?
            WHERE (r.published=1 OR r.author_id=? OR i.release_id IS NOT NULL)
            """;

    List<Listing> catalog(long user) {
        return db.query("SELECT r.id,r.author_id,r.published,r.manifest,r.created_at,i.release_id " + VISIBLE + " ORDER BY r.id DESC",
                (rs,n) -> new Listing(rs.getLong(1),rs.getLong(2),user==rs.getLong(2),rs.getBoolean(3),
                        rs.getObject(6)!=null,decode(rs.getString(4),Manifest.class),rs.getTimestamp(5).toLocalDateTime()),user,user);
    }

    Installed download(long user, long id) {
        return db.query("SELECT r.manifest,r.source " + VISIBLE + " AND r.id=?",
                (rs,n) -> new Installed(id,decode(rs.getString(1),Manifest.class),rs.getString(2),null,0),user,user,id)
                .stream().findFirst().orElseThrow(ExtensionStore::missing);
    }

    void publish(long user, long id, boolean value) {
        if (db.update("UPDATE mn_ext_release SET published=? WHERE id=? AND author_id=?",value,id,user)==0) throw missing();
    }

    @Transactional
    public void install(long user, long id, Set<String> grants) {
        var listing = db.query("SELECT author_id,manifest FROM mn_ext_release WHERE id=? AND (published=1 OR author_id=?) FOR UPDATE",
                (rs,n) -> Map.entry(rs.getLong(1),decode(rs.getString(2),Manifest.class)),id,user)
                .stream().findFirst().orElseThrow(ExtensionStore::missing);
        var m = listing.getValue();
        if (!m.permissions().equals(grants)) throw new BizException("请逐项核对并授权所列权限");
        db.update("""
                INSERT INTO mn_ext_install(user_id,author_id,plugin_key,release_id,grants_json,state_json,revision)
                VALUES(?,?,?,?,?,'{}',?) ON DUPLICATE KEY UPDATE release_id=VALUES(release_id),
                grants_json=VALUES(grants_json),revision=revision+1
                """,user,listing.getKey(),m.id(),id,encode(grants),UUID.randomUUID().getMostSignificantBits());
    }

    void uninstall(long user, long id) {
        if (db.update("DELETE FROM mn_ext_install WHERE user_id=? AND release_id=?",user,id)==0) throw missing();
    }

    Map<Long,Manifest> active(long user) {
        Map<Long,Manifest> list = new LinkedHashMap<>();
        db.query("SELECT r.id,r.manifest FROM mn_ext_install i JOIN mn_ext_release r ON r.id=i.release_id WHERE i.user_id=? ORDER BY r.id",
                rs -> { list.put(rs.getLong(1),decode(rs.getString(2),Manifest.class)); },user);
        return list;
    }

    Installed installed(long user, long id) {
        return db.query("""
                SELECT r.manifest,r.source,i.state_json,i.revision,i.grants_json FROM mn_ext_release r
                JOIN mn_ext_install i ON r.id=i.release_id WHERE i.user_id=? AND r.id=?
                """,(rs,n) -> {
            Manifest m = decode(rs.getString(1),Manifest.class);
            if (!m.permissions().equals(decode(rs.getString(5),Set.class))) throw missing();
            return new Installed(id,m,rs.getString(2),decode(rs.getString(3),JsonNode.class),rs.getLong(4));
        },user,id).stream().findFirst().orElseThrow(ExtensionStore::missing);
    }

    void save(long user, Installed item, JsonNode state) {
        String value = encode(state);
        if (!state.isObject() || value.length()>32768) throw new BizException("插件存储必须是 32K 字符以内的对象");
        if (db.update("UPDATE mn_ext_install SET state_json=?,revision=revision+1 WHERE user_id=? AND release_id=? AND revision=?",
                value,user,item.id(),item.revision())==0) throw new BizException("插件状态已改变，请刷新");
    }

    void log(long user, String tool, String status) {
        db.update("INSERT INTO mn_ext_log(user_id,tool,status) VALUES(?,?,?)",user,tool,status);
    }

    List<Log> logs(long user) {
        return db.query("SELECT tool,status,created_at FROM mn_ext_log WHERE user_id=? ORDER BY id DESC LIMIT 100",
                (rs,n) -> new Log(rs.getString(1),rs.getString(2),rs.getTimestamp(3).toLocalDateTime()),user);
    }

    static BizException missing() { return new BizException("未找到插件版本，或没有访问权限"); }
}
