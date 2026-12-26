package org.example.mynote.plugin;

import com.fasterxml.jackson.databind.*;
import lombok.RequiredArgsConstructor;
import org.example.mynote.common.BizException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Statement;
import java.util.*;

@Repository
@RequiredArgsConstructor
public class PluginStore {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    public record Definition(String pluginId,Long marketId,String derivedFrom,PluginSpec spec) {}
    public record Saved(JsonNode value,long run,String time) {}
    public record Grant(String consumer,String source,String tool,String field,String policy) {}
    public String encode(Object value) {
        try {return json.writeValueAsString(value);}
        catch (Exception e) {throw new BizException("插件定义无法序列化");}
    }
    public String hash(Object... components) {
        try {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(components)));}
        catch (Exception e) {throw new BizException("无法核对运行条件");}
    }
    public static String identity(String namespace,Object... parts) {
        return UUID.nameUUIDFromBytes((namespace+Arrays.toString(parts)).getBytes(StandardCharsets.UTF_8)).toString();
    }
    public static String extension(long author,String key) {return identity("extension",author,key);}
    private <T> T parse(String value,Class<T> type) {
        try {return json.readValue(value,type);}
        catch (Exception e) {throw new BizException("插件定义读取失败");}
    }
    public Definition get(String kind,long owner,long row) {
        return db.query("SELECT plugin_id,market_id,derived_from,spec FROM mn_plugin_definition WHERE kind=? AND owner_id=? AND row_id=?",
                (r,n)->new Definition(r.getString(1),r.getObject(2,Long.class),r.getString(3),parse(r.getString(4),PluginSpec.class)),
                kind,owner,row).stream().findFirst().orElseGet(()->new Definition(identity(kind,owner,row),kind.equals("M")?row:null,null,PluginSpec.EMPTY));
    }
    public Long row(String kind,long user,String pid) {
        return db.query("SELECT row_id FROM mn_plugin_definition WHERE owner_id=? AND kind=? AND plugin_id=?",
                (r,n)->r.getLong(1),user,kind,pid).stream().findFirst().orElse(null);
    }
    public void put(String kind,long user,long row,Definition d) {
        var raw=encode(d.spec);
        if (raw.length()>65536) throw new BizException("插件定义过长");
        var conflict=row(kind,user,d.pluginId);
        if (conflict!=null && conflict!=row) throw new BizException("该插件已存在，请更新原条目");
        var old=get(kind,user,row);
        if (kind.equals("T")) {
            if (!old.pluginId.equals(d.pluginId)) clear(user,old.pluginId);
            for (var f:old.spec.open()) {
                var field=d.spec.open().stream().filter(x->x.key().equals(f.key())).findFirst();
                if (field.isEmpty() || !Objects.equals(field.get().type(),f.type()) || !Objects.equals(field.get().source(),f.source())) {
                    db.update("DELETE FROM mn_plugin_result WHERE user_id=? AND plugin_id=? AND field_key=?",user,d.pluginId,f.key());
                    db.update("DELETE FROM mn_plugin_grant WHERE user_id=? AND source_id=? AND field_key=?",user,d.pluginId,f.key());
                }
            }
        }
        db.update("DELETE FROM mn_plugin_definition WHERE kind=? AND owner_id=? AND row_id=?",kind,user,row);
        db.update("INSERT INTO mn_plugin_definition(kind,row_id,owner_id,plugin_id,market_id,derived_from,spec) VALUES(?,?,?,?,?,?,?)",
                kind,row,user,d.pluginId,d.marketId,d.derivedFrom,raw);
    }
    public void remove(String kind,long user,long row) {
        if (kind.equals("T")) clear(user,get(kind,user,row).pluginId);
        db.update("DELETE FROM mn_plugin_definition WHERE kind=? AND owner_id=? AND row_id=?",kind,user,row);
    }
    public void clear(long user,String pid) {
        db.update("DELETE FROM mn_plugin_result WHERE user_id=? AND plugin_id=?",user,pid);
        db.update("DELETE FROM mn_plugin_grant WHERE user_id=? AND (source_id=? OR consumer=?)",user,pid,pid);
    }
    public PluginSpec arguments(long user,PluginSpec.Target t) {
        return db.query("SELECT spec FROM mn_plugin_argument WHERE user_id=? AND plugin_id=? AND tool_key=?",
                (r,n)->parse(r.getString(1),PluginSpec.class),user,t.pluginId(),t.toolKey()).stream().findFirst().orElse(PluginSpec.EMPTY);
    }
    @Transactional
    public void arguments(long user,PluginSpec.Target t,PluginSpec spec) {
        clear(user,t.pluginId());
        db.update("REPLACE INTO mn_plugin_argument(user_id,plugin_id,tool_key,spec) VALUES(?,?,?,?)",user,t.pluginId(),t.toolKey(),encode(spec));
    }
    public void forgetNote(long user,long note) {
        db.update("DELETE FROM mn_plugin_result WHERE user_id=? AND note_id=?",user,note);
    }
    public List<Grant> grants(long user) {
        return db.query("SELECT consumer,source_id,tool_key,field_key,policy FROM mn_plugin_grant WHERE user_id=?",
                (r,n)->new Grant(r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5)),user);
    }
    public void grant(long user,Grant g,boolean allow) {
        if (allow) db.update("REPLACE INTO mn_plugin_grant(user_id,consumer,source_id,tool_key,field_key,policy) VALUES(?,?,?,?,?,?)",
                user,g.consumer,g.source,g.tool,g.field,g.policy);
        else {
            db.update("DELETE FROM mn_plugin_grant WHERE user_id=? AND consumer=? AND source_id=? AND tool_key=? AND field_key=?",
                    user,g.consumer,g.source,g.tool,g.field);
            db.update("DELETE FROM mn_plugin_result WHERE user_id=? AND plugin_id=?",user,g.consumer);
        }
    }
    public long start(long user,String runtime) {
        var keys=new GeneratedKeyHolder();
        db.update(c->{
            var p=c.prepareStatement("INSERT INTO mn_plugin_run(user_id,tool,status) VALUES(?,?,'running')",Statement.RETURN_GENERATED_KEYS);
            p.setLong(1,user); p.setString(2,runtime); return p;
        },keys);
        return Objects.requireNonNull(keys.getKey()).longValue();
    }
    public void end(long run,String status) {db.update("UPDATE mn_plugin_run SET status=? WHERE id=?",status,run);}
    public Optional<Saved> read(long user,long note,PluginSpec.Target t,String key,String scope) {
        return db.query("""
                SELECT value_json,run_id,created_at FROM mn_plugin_result
                WHERE user_id=? AND note_id=? AND plugin_id=? AND tool_key=? AND field_key=? AND scope_hash=?
                """,(r,n)->new Saved(parse(r.getString(1),JsonNode.class),r.getLong(2),r.getString(3)),
                user,note,t.pluginId(),t.toolKey(),key,scope).stream().findFirst();
    }
    public boolean exists(long user,long note,PluginSpec.Target t,String key) {
        return Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM mn_plugin_result WHERE user_id=? AND note_id=? AND plugin_id=? AND tool_key=? AND field_key=?)
                """,Boolean.class,user,note,t.pluginId(),t.toolKey(),key));
    }
    @Transactional
    public void save(long user,long note,PluginSpec.Target t,String scope,long run,Map<String,JsonNode> fields) {
        for (var e:fields.entrySet()) db.update("""
                INSERT INTO mn_plugin_result(user_id,note_id,plugin_id,tool_key,field_key,scope_hash,value_json,run_id)
                VALUES(?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE
                value_json=IF(run_id<VALUES(run_id),VALUES(value_json),value_json),
                created_at=IF(run_id<VALUES(run_id),VALUES(created_at),created_at),run_id=GREATEST(run_id,VALUES(run_id))
                """,user,note,t.pluginId(),t.toolKey(),e.getKey(),scope,encode(e.getValue()),run);
    }
}
