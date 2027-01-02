package org.example.mynote.plugin.ext;

import com.fasterxml.jackson.databind.*;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.example.mynote.common.BizException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.*;

import static org.example.mynote.plugin.ext.V2Package.require;

/** Only the deployment operator supplies destinations, contracts and credential handlers. */
@Component
public class ServiceRegistry {
    public record Disclosure(String id,int version,String operator,String destination,String retention,
                             String auth,String settings,String hint,Map<String,String> scopes,String fingerprint) {}
    record Config(String id,int version,String operator,String destination,String retention,String auth,
                  String settings,String hint,Map<String,String> scopes,Map<String,JsonNode> contracts,
                  String keyEnv,String authorize,String clientId,String callback,String scope) {}
    public interface Adapter {
        String id();
        default boolean canRemember() { return false; }
        UUID connect(String account,String secret);
        JsonNode call(UUID session,String tool,JsonNode args);
        void close(UUID session);
    }
    private final Map<String,Config> configs=new HashMap<>();
    private final Map<String,Adapter> local=new HashMap<>();
    private final ObjectMapper json;
    private final RemoteTools remote;
    private final PluginTransport transport;
    private final Set<String> disabled;
    private final boolean parse;

    ServiceRegistry(ObjectMapper json,RemoteTools remote,List<Adapter> adapters,
                    @Value("${XIAOWO_V2_SERVICES:[]}") String extra,
                    @Value("${XIAOWO_V2_DISABLED:}") String off,
                    @Value("${XIAOWO_V2_DOCUMENTS:true}") boolean parse) throws IOException {
        this.json=json;
        this.remote=remote;
        this.transport=new PluginTransport(json);
        this.disabled=new HashSet<>(Arrays.asList(off.split(",")));
        this.parse=parse;
        adapters.forEach(a->local.put(a.id(),a));
        try (var stream=new ClassPathResource("platform/services.json").getInputStream()) {
            for (var c:json.readValue(stream,Config[].class)) configs.put(c.id(),c);
        }
        for (var c:json.readValue(extra,Config[].class)) {
            if (configs.putIfAbsent(c.id(),c)!=null || !V2Package.key(c.id()) || c.keyEnv()==null ||
                    !c.keyEnv().matches("XIAOWO_SERVICE_KEY_[A-Z0-9_]+") || !Set.of("secretForm","oauth").contains(c.auth()))
                throw new IOException("插件服务登记无效");
            for (String scope:c.scopes().values())
                require(scope.matches("service[.][a-zA-Z0-9._-]+"),"请使用 service. 业务权限");
        }
    }
    public Set<String> callbackOrigins() {
        var origins=new HashSet<String>();
        for (var c:configs.values()) if ("oauth".equals(c.auth()) && !disabled.contains(c.id())) {
            try { origins.add(origin(config(c.id()))); }
            catch (BizException ignored) { /* Incomplete registrations are never advertised. */ }
        }
        return origins;
    }
    static String origin(Config c) {return "https://"+URI.create(c.authorize()).getRawAuthority();}
    boolean documents() {return parse;}
    Config config(String id) {
        var c=configs.get(id);
        require(c!=null && !disabled.contains(id),"服务未登记或暂不可用");
        if (local.get(id)==null) {
            remote.checkEndpoint(c.destination());
            require(c.destination().startsWith("https://") && System.getenv(c.keyEnv())!=null &&
                    System.getenv(c.keyEnv()).length()>=48,"服务未完成安全配置");
            if ("oauth".equals(c.auth())) {
                remote.checkEndpoint(c.authorize());
                require(c.authorize().startsWith("https://") && c.callback()!=null &&
                        c.callback().matches("https://[a-zA-Z0-9.-]+(:[0-9]+)?/api/auth/plugin-return") &&
                        c.clientId()!=null && c.scope()!=null,"授权回调未登记");
            }
        }
        return c;
    }
    Disclosure resolve(V2Package.Connection binding) {
        var c=config(binding.serviceId());
        require(c.version()==binding.version() && c.auth().equals(binding.auth()) &&
                (c.settings()==null || c.settings().startsWith("https://")),"服务版本或连接方法不匹配");
        return new Disclosure(c.id(),c.version(),c.operator(),c.destination(),c.retention(),c.auth(),c.settings(),
                c.hint(),c.scopes(),V2Package.digest(json.valueToTree(c).toString()));
    }
    void contract(Disclosure d,String tool,JsonNode input,JsonNode output) {
        var spec=config(d.id()).contracts().get(tool);
        require(spec!=null && input.equals(spec.get("input")) && output.equals(spec.get("output")),"服务工具契约不匹配");
    }
    void check(Manifest m,boolean health) {
        for (var binding:m.platform().connections()) {
            var d=resolve(binding);
            require(d.equals(m.platform().services().get(binding.id())),"接收方或契约已变更，请安装新版本并重新授权");
            if (health && local.get(d.id())==null)
                require(dispatch(d.id(),"health","-","-",json.createObjectNode()).path("version").asInt()==d.version(),"服务版本异常");
        }
    }
    Adapter adapter(String id) {return local.get(id);}

    JsonNode dispatch(String id,String tool,String install,String handle,JsonNode args) {
        var c=config(id);
        String token=Jwts.builder().setAudience(id).setSubject(install).setId(UUID.randomUUID().toString())
                .claim("version",c.version()).claim("tool",tool).claim("account",handle)
                .setExpiration(new Date(System.currentTimeMillis()+30000))
                .signWith(Keys.hmacShaKeyFor(System.getenv(c.keyEnv()).getBytes(java.nio.charset.StandardCharsets.UTF_8))).compact();
        var req=HttpRequest.newBuilder(URI.create(c.destination())).header("Authorization","Bearer "+token);
        transport.post(req,json.createObjectNode().put("tool",tool).set("args",args));
        var reply=transport.exchange(req,System.nanoTime()+Duration.ofSeconds(15).toNanos(),PluginTransport.Mode.HTTP,null);
        if (reply.data().path("expired").asBoolean()) throw new BizException(org.example.mynote.common.ResultCode.NOT_FOUND,"连接失效，请重新连接");
        return reply.data();
    }
}
