package org.example.mynote.plugin.ext;

import com.fasterxml.jackson.databind.*;
import lombok.RequiredArgsConstructor;
import org.example.mynote.common.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import static org.example.mynote.plugin.ext.V2Package.require;

@Service
@RequiredArgsConstructor
public class PluginAccounts {
    record Scope(long user,String plugin,String install,long revision,String login,String binding,String service) {}
    record Account(UUID id,String label,long expires,UUID savedId) {}
    private record Session(Account account,UUID handle,String source) {}
    record State(List<Account> accounts,UUID current) {}
    private record Redirect(Scope owner,String verifier,String address,long expires) {}
    private record Grant(Scope owner,String verifier,String browser,long expires,String code) {}
    private final ServiceRegistry registry;
    private final ObjectMapper json;
    private final Map<Scope,Map<UUID,Session>> sessions=new ConcurrentHashMap<>();
    private final Map<Scope,UUID> active=new ConcurrentHashMap<>();
    private final Map<UUID,Redirect> starts=new ConcurrentHashMap<>();
    private final Map<UUID,Grant> grants=new ConcurrentHashMap<>();

    State state(Scope scope) {
        long now=System.currentTimeMillis();
        var accounts=sessions.getOrDefault(scope,Map.of()).values().stream().map(Session::account)
                .filter(a->a.expires>now).toList();
        var current=active.get(scope);
        return new State(accounts,accounts.stream().anyMatch(a->a.id.equals(current))?current:null);
    }
    void select(Scope scope,UUID id) {
        require(id!=null && state(scope).accounts.stream().anyMatch(a->a.id.equals(id)),"请重新连接账号");
        active.put(scope,id);
    }
    private Session session(Scope scope,UUID id) {
        var s=id==null?null:sessions.getOrDefault(scope,Map.of()).get(id);
        if (s==null || s.account.expires<=System.currentTimeMillis() || !id.equals(active.get(scope)))
            throw new BizException(ResultCode.NOT_FOUND,"连接已变化或过期，请重新连接");
        return s;
    }
    String source(Scope scope,UUID id) {return session(scope,id).source;}
    void connect(Scope scope,String account,String secret) {
        connect(scope,account,secret,null);
    }
    Account connect(Scope scope,String account,String secret,UUID savedId) {
        require("secretForm".equals(registry.config(scope.service).auth()) && account!=null && !account.isBlank() &&
                account.length()<=254 && secret!=null && !secret.isBlank() && secret.length()<=4096,"请核对账号和授权信息");
        return establish(scope,account,json.createObjectNode().put("account",account).put("secret",secret),savedId);
    }
    private Account establish(Scope scope,String account,JsonNode data,UUID savedId) {
        require(state(scope).accounts.size()<4 && sessions.size()<1024,"连接已满，请先断开其他账号");
        var adapter=registry.adapter(scope.service);
        UUID handle;
        if (adapter!=null) handle=adapter.connect(account,data.path("secret").asText());
        else {
            var response=registry.dispatch(scope.service,"connect",scope.install,"-",data);
            try {handle=UUID.fromString(response.path("handle").asText());}
            catch (IllegalArgumentException e) {throw new BizException("账号授权未成功");}
            account=response.path("account").asText();
            require(!account.isBlank() && account.length()<=254,"服务未返回有效账号");
        }
        String label=account.substring(0,1)+"•••"+(account.length()>5?account.substring(account.length()-3):"");
        var id=UUID.randomUUID();
        var s=new Session(new Account(id,label+" · "+id.toString().substring(0,4),System.currentTimeMillis()+590000,savedId),
                handle,V2Package.digest(scope.install+scope.service+account));
        sessions.compute(scope,(k,group)->{
            if (group==null) group=new ConcurrentHashMap<>();
            group.put(id,s);
            return group;
        });
        active.put(scope,id);
        return s.account;
    }
    JsonNode call(Scope scope,UUID id,String tool,JsonNode args) {
        var session=session(scope,id);
        var adapter=registry.adapter(scope.service);
        JsonNode result;
        try {
            result=adapter==null?registry.dispatch(scope.service,tool,scope.install,session.handle.toString(),args)
                    :adapter.call(session.handle,tool,args);
        } catch (BizException e) {
            if (e.getCode().equals(ResultCode.NOT_FOUND.getCode())) disconnect(scope,id);
            throw e;
        }
        // A different active account invalidates this response, not the old connection.
        session(scope,id);
        return result;
    }
    void disconnect(Scope scope,UUID id) {
        require(id!=null,"请选择账号");
        var group=sessions.get(scope);
        if (group==null) return;
        var old=group.remove(id);
        active.remove(scope,id);
        if (old!=null) {
            var adapter=registry.adapter(scope.service);
            if (adapter!=null) adapter.close(old.handle);
            else try { registry.dispatch(scope.service,"revoke",scope.install,old.handle.toString(),json.createObjectNode()); }
            catch (BizException ignored) { /* Local revocation is final even during outages. */ }
        }
    }
    void forget(Scope owner,UUID savedId) {
        sessions.forEach((scope,items)->{
            if (scope.user==owner.user && scope.install.equals(owner.install) && scope.plugin.equals(owner.plugin)
                    && scope.binding.equals(owner.binding) && scope.service.equals(owner.service))
                items.forEach((id,s)->{if(savedId.equals(s.account.savedId)) disconnect(scope,id);});
        });
    }
    void clear(long user,String pid) {
        sessions.forEach((scope,items)->{
            if (scope.user==user && scope.plugin.equals(pid)) items.keySet().forEach(id->disconnect(scope,id));
        });
        grants.values().removeIf(g->g.owner.user==user && g.owner.plugin.equals(pid));
        starts.values().removeIf(g->g.owner.user==user && g.owner.plugin.equals(pid));
    }
    private static String encode(String value) {return URLEncoder.encode(value,StandardCharsets.UTF_8);}
    UUID begin(Scope scope,boolean settings) {
        var c=registry.config(scope.service);
        require(starts.size()<512 && grants.size()<512,"授权繁忙，请稍后再试");
        UUID state=UUID.randomUUID();
        String verifier=null,url=c.settings();
        if (!settings) {
            require("oauth".equals(c.auth()),"服务尚未开放授权回调");
            byte[] random=new byte[32];
            new SecureRandom().nextBytes(random);
            var base64=Base64.getUrlEncoder().withoutPadding();
            verifier=base64.encodeToString(random);
            String challenge=base64.encodeToString(HexFormat.of().parseHex(V2Package.digest(verifier)));
            url=c.authorize()+"?response_type=code&response_mode=form_post&code_challenge_method=S256&code_challenge="+challenge
                    +"&state="+state+"&client_id="+encode(c.clientId())+"&redirect_uri="+encode(c.callback())+"&scope="+encode(c.scope());
        }
        require(url!=null && url.startsWith("https://"),"未登记跳转地址");
        starts.put(state,new Redirect(scope,verifier,url,System.currentTimeMillis()+180000));
        return state;
    }
    record Launch(String url,boolean oauth) {}
    Launch redirect(UUID id,String browser) {
        var start=starts.get(id);
        require(start!=null && start.expires>System.currentTimeMillis(),"链接已过期");
        // Publish the pending grant before a poll can see that the launch is consumed.
        starts.compute(id,(key,pending)->{
            require(pending==start,"链接已使用");
            if (start.verifier!=null) grants.put(id,new Grant(start.owner,start.verifier,browser,start.expires,null));
            return null;
        });
        return new Launch(start.address,start.verifier!=null);
    }
    void callback(UUID id,String browser,String code,String origin) {
        grants.compute(id,(key,g)->{
            require(g!=null && ServiceRegistry.origin(registry.config(g.owner.service)).equals(origin)
                    && g.browser.equals(browser) && g.code==null && g.expires>System.currentTimeMillis(),"授权已失效");
            if (code==null) return null; // The provider returned an error instead of an authorization code.
            require(!code.isBlank() && code.length()<=4096,"授权码无效");
            return new Grant(g.owner,g.verifier,g.browser,g.expires,code);
        });
    }
    boolean finish(Scope scope,UUID id) {
        require(id!=null,"授权已取消");
        var pending=starts.get(id);
        if (pending!=null) {
            require(pending.owner.equals(scope) && pending.verifier!=null &&
                    pending.expires>System.currentTimeMillis(),"授权已失效");
            return false;
        }
        var g=grants.get(id);
        require(g!=null && g.owner.equals(scope) && g.expires>System.currentTimeMillis(),"授权已失效");
        if (g.code==null) return false;
        require(grants.remove(id,g),"此授权已使用");
        establish(scope,null,json.createObjectNode().put("code",g.code).put("verifier",g.verifier)
                .put("redirectUri",registry.config(scope.service).callback()),null);
        return true;
    }
    @Scheduled(fixedDelay=30000)
    public void sweep() {
        long now=System.currentTimeMillis();
        starts.values().removeIf(s->s.expires<=now);
        grants.values().removeIf(s->s.expires<=now);
        sessions.forEach((scope,items)->{
            items.values().removeIf(s->{
                if (s.account.expires>now) return false;
                active.remove(scope,s.account.id);
                return true;
            });
            sessions.computeIfPresent(scope,(k,m)->m.isEmpty()?null:m);
        });
    }
}
