package org.example.mynote.plugin.ext;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.*;
import lombok.RequiredArgsConstructor;
import org.example.mynote.common.BizException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.*;
import org.example.mynote.plugin.PluginStore;
import org.example.mynote.plugin.PluginSpec;

@Repository
@RequiredArgsConstructor
public class ExtensionStore {
    public record Listing(long id, long authorId, boolean mine, boolean published, boolean installed,
                          Manifest manifest, LocalDateTime createdAt,
                          long likeCount, long commentCount, long useCount, boolean liked, String authorName, String pluginId, boolean enabled, Long connectionId,boolean official) {}
    public record Connection(long id,String name,String endpoint) {}
    public record Installed(long id, Manifest manifest, String source, JsonNode state, long revision) {}
    public record Log(String tool, String status, LocalDateTime createdAt) {}
    public record LikeState(boolean liked, long likeCount) {}
    public record Comment(long id, long userId, String userName, String userAvatar, String content, LocalDateTime createdAt) {}
    private record Plugin(long authorId, String key) {}

    private static Comment commentRow(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new Comment(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getTimestamp(6).toLocalDateTime());
    }
    private final PluginStore plugins;
    private final ServiceRegistry registry;
    private final PluginAccounts accounts;
    @org.springframework.beans.factory.annotation.Value("${XIAOWO_PLUGIN_V2:root}")
    private String rollout;
    private volatile boolean seeded;

    boolean pilot(long user) {
        if ("all".equals(rollout)) return true;
        if ("off".equals(rollout)) return false;
        var names=Arrays.asList(rollout.split(","));
        return names.contains(String.valueOf(user)) || names.contains("root") && Boolean.TRUE.equals(
                db.queryForObject("SELECT EXISTS(SELECT 1 FROM mn_user WHERE id=? AND account='root')",Boolean.class,user));
    }
    void requirePilot(long user) {
        if (!pilot(user)) throw new BizException("插件平台 V2 暂未向此账号开放");
    }
    private synchronized void seed() {
        if (seeded) return;
        var authors=db.query("SELECT id FROM mn_user WHERE account='root'",(r,n)->r.getLong(1));
        if (authors.isEmpty()) return;
        try {
            var resolver=new org.springframework.core.io.support.PathMatchingResourcePatternResolver();
            var bundles=new TreeMap<String,Map<String,String>>();
            for (var resource:resolver.getResources("classpath*:platform/*/**/*.json")) {
                var url=resource.getURL().toString();
                String[] pair=url.substring(url.lastIndexOf("/platform/")+10).split("/",2);
                try (var input=resource.getInputStream()) {
                    bundles.computeIfAbsent(pair[0],k->new TreeMap<>()).put(pair[1],new String(input.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                }
            }
            for (var files:bundles.values()) {
                try {
                    var m=new V2Package(json,files,registry).compile();
                    db.update("INSERT IGNORE INTO mn_ext_release(author_id,plugin_key,version,manifest,source,published) VALUES(?,?,?,?,?,1)",
                            authors.get(0),m.id(),m.version(),encode(m),encode(files));
                } catch (BizException e) {
                    org.slf4j.LoggerFactory.getLogger(ExtensionStore.class).warn("内置插件不可用 {}",e.getMessage());
                }
            }
            seeded=true;
        } catch (java.io.IOException e) {throw new BizException("内置插件包无法读取");}
    }
    void check(long user,Manifest m) {
        requirePilot(user);
        registry.check(m,false);
    }
    public boolean available(long user,Manifest m) {
        try {check(user,m);return true;} catch (BizException e) {return false;}
    }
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

    public List<Listing> catalog(long user) {
        boolean allowed=pilot(user);
        if (allowed && !seeded) seed();
        return db.query("""
                SELECT r.id,r.author_id,r.published,r.manifest,r.created_at,i.release_id,
                  (SELECT COUNT(*) FROM mn_ext_like l WHERE l.author_id=r.author_id AND l.plugin_key=r.plugin_key),
                  (SELECT COUNT(*) FROM mn_ext_comment c WHERE c.author_id=r.author_id AND c.plugin_key=r.plugin_key),
                  (SELECT COUNT(*) FROM mn_ext_use u WHERE u.author_id=r.author_id AND u.plugin_key=r.plugin_key),
                  EXISTS(SELECT 1 FROM mn_ext_like l WHERE l.user_id=? AND l.author_id=r.author_id AND l.plugin_key=r.plugin_key),
                  (SELECT username FROM mn_user WHERE id=r.author_id),r.plugin_key,
                  COALESCE((SELECT enabled FROM mn_plugin_binding b WHERE b.user_id=i.user_id AND b.release_id=r.id),1),
                  (SELECT connection_id FROM mn_plugin_binding b WHERE b.user_id=i.user_id AND b.release_id=r.id),
                  EXISTS(SELECT 1 FROM mn_user WHERE id=r.author_id AND account='root'),i.grants_json
                """ + VISIBLE + " ORDER BY r.id DESC",
                (rs,n) -> {
                    var manifest=decode(rs.getString(4),Manifest.class);
                    boolean authorized=rs.getObject(6)==null || manifest.permissions().equals(decode(rs.getString(16),Set.class));
                    return new Listing(rs.getLong(1),rs.getLong(2),user==rs.getLong(2),rs.getBoolean(3),
                        rs.getObject(6)!=null,manifest.portable(),rs.getTimestamp(5).toLocalDateTime(),
                        rs.getLong(7),rs.getLong(8),rs.getLong(9),rs.getBoolean(10),rs.getString(11),
                        PluginStore.extension(rs.getLong(2),rs.getString(12)),authorized && rs.getBoolean(13),rs.getObject(14,Long.class),rs.getBoolean(15));
                },user,user,user).stream().filter(r->!r.manifest().v2() || allowed || r.installed()).toList();
    }

    Installed download(long user, long id) {
        return db.query("SELECT r.manifest,r.source " + VISIBLE + " AND r.id=?",
                (rs,n) -> new Installed(id,decode(rs.getString(1),Manifest.class),rs.getString(2),null,0),user,user,id)
                .stream().findFirst().orElseThrow(ExtensionStore::missing);
    }

    void publish(long user, long id, boolean value) {
        if (value) {
            var item=download(user,id);
            if (item.manifest().v2()) {
                check(user,item.manifest());
                registry.check(item.manifest(),true);
            }
            PluginSpec.checkPublic(encode(item.manifest().portable())+" "+Objects.toString(item.source(),""));
        }
        if (db.update("UPDATE mn_ext_release SET published=? WHERE id=? AND author_id=?",value,id,user)==0) throw missing();
    }

    @Transactional
    public void install(long user, long id, Set<String> grants,String digest) {
        var listing = db.query("SELECT author_id,manifest FROM mn_ext_release WHERE id=? AND (published=1 OR author_id=?) FOR UPDATE",
                (rs,n) -> Map.entry(rs.getLong(1),decode(rs.getString(2),Manifest.class)),id,user)
                .stream().findFirst().orElseThrow(ExtensionStore::missing);
        var m = listing.getValue();
        String pid=PluginStore.extension(listing.getKey(),m.id());
        if (m.v2()) {
            requirePilot(user);
            if (!m.platform().digest().equals(digest)) throw new BizException("请重新核对插件版本与接收方");
            registry.check(m,true);
        }
        if (!m.permissions().equals(grants)) throw new BizException("请逐项核对并授权所列权限");
        db.update("""
                INSERT INTO mn_ext_install(user_id,author_id,plugin_key,release_id,grants_json,state_json,revision)
                VALUES(?,?,?,?,?,'{}',?) ON DUPLICATE KEY UPDATE release_id=VALUES(release_id),
                grants_json=VALUES(grants_json),revision=revision+1
                """,user,listing.getKey(),m.id(),id,encode(grants),UUID.randomUUID().getMostSignificantBits());
        accounts.clear(user,pid);
        if (m.v2()) {
            db.update("""
                INSERT INTO mn_ext_v2_install(install_id,user_id,plugin_id,release_id,digest) VALUES(?,?,?,?,?)
                ON DUPLICATE KEY UPDATE release_id=VALUES(release_id),digest=VALUES(digest),granted_at=CURRENT_TIMESTAMP(3)
                """,UUID.randomUUID().toString(),user,pid,id,digest);
        } else db.update("DELETE FROM mn_ext_v2_install WHERE user_id=? AND plugin_id=?",user,pid);
        plugins.clear(user,pid);
        db.update("DELETE FROM mn_plugin_binding WHERE user_id=? AND release_id IN (SELECT id FROM mn_ext_release WHERE author_id=? AND plugin_key=? AND id<>?)",
                user,listing.getKey(),m.id(),id);
        // The plugin author trying their own release does not count as another user installing it.
        if (user != listing.getKey()) {
            db.update("INSERT IGNORE INTO mn_ext_use(user_id,author_id,plugin_key) VALUES(?,?,?)",
                    user, listing.getKey(), m.id());
        }
    }

    @Transactional
    public void uninstall(long user, long id) {
        var key=pluginOf(user,id);
        plugins.clear(user,PluginStore.extension(key.authorId,key.key));
        accounts.clear(user,PluginStore.extension(key.authorId,key.key));
        db.update("DELETE FROM mn_ext_v2_install WHERE user_id=? AND release_id=?",user,id);
        db.update("DELETE FROM mn_plugin_argument WHERE user_id=? AND plugin_id=?",user,PluginStore.extension(key.authorId,key.key));
        db.update("DELETE FROM mn_plugin_binding WHERE user_id=? AND release_id=?",user,id);
        if (db.update("DELETE FROM mn_ext_install WHERE user_id=? AND release_id=?",user,id)==0) throw missing();
    }

    Map<Long,Manifest> active(long user) {
        Map<Long,Manifest> list = new LinkedHashMap<>();
        db.query("SELECT r.id,r.manifest FROM mn_ext_install i JOIN mn_ext_release r ON r.id=i.release_id WHERE i.user_id=? AND NOT EXISTS(SELECT 1 FROM mn_plugin_binding b WHERE b.user_id=i.user_id AND b.release_id=r.id AND b.enabled=0) ORDER BY r.id",
                rs -> { list.put(rs.getLong(1),decode(rs.getString(2),Manifest.class)); },user);
        return list;
    }

    public Installed installed(long user, long id) {
        return db.query("""
                SELECT r.manifest,r.source,i.state_json,i.revision,i.grants_json,c.endpoint FROM mn_ext_release r
                JOIN mn_ext_install i ON r.id=i.release_id
                LEFT JOIN mn_plugin_binding b ON b.user_id=i.user_id AND b.release_id=i.release_id
                LEFT JOIN mn_plugin_connection c ON c.id=b.connection_id AND c.user_id=i.user_id
                WHERE i.user_id=? AND r.id=? AND COALESCE(b.enabled,1)=1
                """,(rs,n) -> {
            Manifest m = decode(rs.getString(1),Manifest.class);
            if (!m.permissions().equals(decode(rs.getString(5),Set.class))) throw missing();
            return new Installed(id,"mcp".equals(m.runtime())?m.endpoint(rs.getString(6)):m,rs.getString(2),decode(rs.getString(3),JsonNode.class),rs.getLong(4));
        },user,id).stream().findFirst().orElseThrow(ExtensionStore::missing);
    }

    List<Connection> connections(long user) {
        return db.query("SELECT id,name,endpoint FROM mn_plugin_connection WHERE user_id=?",
                (r,n)->new Connection(r.getLong(1),r.getString(2),r.getString(3)),user);
    }

    void addConnection(long user, String name, String endpoint) {
        if (name==null || name.isBlank() || name.length()>100 || endpoint.length()>512) throw new BizException("请检查连接名称和地址");
        db.update("INSERT INTO mn_plugin_connection(user_id,name,endpoint) VALUES(?,?,?)",user,name,endpoint);
    }

    @Transactional
    public void bind(long user,long id,Long connection) {
        var key=pluginOf(user,id);
        if (connection!=null && !connections(user).stream().anyMatch(c->c.id==connection)) throw missing();
        if (db.update("UPDATE mn_ext_install SET revision=revision+1 WHERE user_id=? AND release_id=?",user,id)==0) throw missing();
        db.update("INSERT INTO mn_plugin_binding(user_id,release_id,connection_id) VALUES(?,?,?) ON DUPLICATE KEY UPDATE connection_id=VALUES(connection_id)",user,id,connection);
        plugins.clear(user,PluginStore.extension(key.authorId,key.key));
    }

    @Transactional
    public void revoke(long user,long id) {
        for (var release:catalog(user)) if (Objects.equals(release.connectionId,id)) bind(user,release.id,null);
        if (db.update("DELETE FROM mn_plugin_connection WHERE user_id=? AND id=?",user,id)==0) throw missing();
    }

    @Transactional
    public void enable(long user,long id,boolean enabled) {
        var key=pluginOf(user,id);
        if (db.update("UPDATE mn_ext_install SET revision=revision+1 WHERE user_id=? AND release_id=?",user,id)==0) throw missing();
        accounts.clear(user,PluginStore.extension(key.authorId,key.key));
        db.update("INSERT INTO mn_plugin_binding(user_id,release_id,enabled) VALUES(?,?,?) ON DUPLICATE KEY UPDATE enabled=VALUES(enabled)",user,id,enabled);
        plugins.clear(user,PluginStore.extension(key.authorId,key.key));
    }

    void save(long user, Installed item, JsonNode state) {
        String value = encode(state);
        if (!state.isObject() || value.length()>32768) throw new BizException("插件存储必须是 32K 字符以内的对象");
        if (db.update("UPDATE mn_ext_install SET state_json=?,revision=revision+1 WHERE user_id=? AND release_id=? AND revision=?",
                value,user,item.id(),item.revision())==0) throw new BizException("插件状态已改变，请刷新");
    }

    /** Resolve a visible release to its plugin identity. Visibility matches the catalog: published, own, or installed. */
    private Plugin pluginOf(long user, long id) {
        return db.query("""
                SELECT r.author_id,r.plugin_key FROM mn_ext_release r
                WHERE r.id=? AND (r.published=1 OR r.author_id=? OR EXISTS (
                  SELECT 1 FROM mn_ext_install i WHERE i.release_id=r.id AND i.user_id=?))
                """, (rs,n) -> new Plugin(rs.getLong(1),rs.getString(2)), id, user, user)
                .stream().findFirst().orElseThrow(ExtensionStore::missing);
    }

    private boolean hasPublished(long authorId, String key) {
        Boolean value = db.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM mn_ext_release WHERE author_id=? AND plugin_key=? AND published=1)",
                Boolean.class, authorId, key);
        return Boolean.TRUE.equals(value);
    }

    @Transactional
    public LikeState like(long user, long id) {
        Plugin plugin = pluginOf(user, id);
        if (!hasPublished(plugin.authorId(), plugin.key())) {
            throw new BizException("插件尚未公开发布，无法点爱心");
        }
        boolean liked;
        int removed = db.update("DELETE FROM mn_ext_like WHERE user_id=? AND author_id=? AND plugin_key=?",
                user, plugin.authorId(), plugin.key());
        if (removed > 0) {
            liked = false;
        } else {
            try {
                db.update("INSERT INTO mn_ext_like(user_id,author_id,plugin_key) VALUES(?,?,?)",
                        user, plugin.authorId(), plugin.key());
            } catch (DuplicateKeyException ignored) {
                // Another request from the same user already added the like.
            }
            liked = true;
        }
        Long count = db.queryForObject("SELECT COUNT(*) FROM mn_ext_like WHERE author_id=? AND plugin_key=?",
                Long.class, plugin.authorId(), plugin.key());
        return new LikeState(liked, count == null ? 0 : count);
    }

    List<Comment> comments(long user, long id) {
        Plugin plugin = pluginOf(user, id);
        return db.query("SELECT id,user_id,user_name,user_avatar,content,created_at FROM mn_ext_comment " +
                "WHERE author_id=? AND plugin_key=? ORDER BY id DESC", ExtensionStore::commentRow,
                plugin.authorId(), plugin.key());
    }

    @Transactional
    public Comment comment(long user, long id, String raw) {
        Plugin plugin = pluginOf(user, id);
        if (!hasPublished(plugin.authorId(), plugin.key())) {
            throw new BizException("插件尚未公开发布，暂时不能评论");
        }
        String content = raw == null ? "" : raw.trim();
        if (content.isEmpty() || content.length() > 1000) {
            throw new BizException("评论内容需为 1 到 1000 个字");
        }
        Object[] profile = db.query("SELECT username,avatar FROM mn_user WHERE id=?",
                        (rs,n) -> new Object[]{rs.getString(1), rs.getString(2)}, user)
                .stream().findFirst().orElseThrow(ExtensionStore::missing);
        KeyHolder keys = new GeneratedKeyHolder();
        db.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO mn_ext_comment(author_id,plugin_key,user_id,user_name,user_avatar,content) VALUES(?,?,?,?,?,?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, plugin.authorId());
            ps.setString(2, plugin.key());
            ps.setLong(3, user);
            ps.setString(4, (String) profile[0]);
            ps.setString(5, (String) profile[1]);
            ps.setString(6, content);
            return ps;
        }, keys);
        Number key = keys.getKey();
        if (key == null) throw new BizException("无法保存评论");
        return db.query("SELECT id,user_id,user_name,user_avatar,content,created_at FROM mn_ext_comment WHERE id=?",
                ExtensionStore::commentRow, key.longValue()).stream().findFirst().orElseThrow(ExtensionStore::missing);
    }

    void deleteComment(long user, long id) {
        long[] owner = db.query("SELECT author_id,user_id FROM mn_ext_comment WHERE id=?",
                        (rs,n) -> new long[]{rs.getLong(1), rs.getLong(2)}, id)
                .stream().findFirst().orElseThrow(ExtensionStore::missing);
        if (owner[0] != user && owner[1] != user) throw new BizException("无权删除这条评论");
        db.update("DELETE FROM mn_ext_comment WHERE id=?", id);
    }

    /** Delete one of the author's own versions. Published or installed versions must be withdrawn first. */
    @Transactional
    public void remove(long user, long id) {
        Object[] row = db.query("SELECT author_id,published FROM mn_ext_release WHERE id=?",
                        (rs,n) -> new Object[]{rs.getLong(1), rs.getBoolean(2)}, id)
                .stream().findFirst().orElseThrow(ExtensionStore::missing);
        if ((Long) row[0] != user) throw new BizException("只能删除自己的插件版本");
        if ((Boolean) row[1]) throw new BizException("请先下架该版本再删除");
        Integer installed = db.queryForObject("SELECT COUNT(*) FROM mn_ext_install WHERE release_id=?",
                Integer.class, id);
        if (installed != null && installed > 0) {
            throw new BizException("仍有用户安装此版本，无法删除");
        }
        db.update("DELETE FROM mn_ext_release WHERE id=?", id);
    }

    void log(long user, String tool, String status) {
        db.update("INSERT INTO mn_ext_log(user_id,tool,status) VALUES(?,?,?)",user,tool,status);
    }

    List<Log> logs(long user) {
        return db.query("""
                SELECT tool,status,created_at FROM mn_ext_log WHERE user_id=?
                UNION ALL SELECT tool,status,created_at FROM mn_plugin_run WHERE user_id=? AND tool NOT LIKE 'ext:%'
                ORDER BY created_at DESC LIMIT 100
                """,(rs,n) -> new Log(rs.getString(1),rs.getString(2),rs.getTimestamp(3).toLocalDateTime()),user,user);
    }

    static BizException missing() { return new BizException("未找到插件版本，或没有访问权限"); }
}
