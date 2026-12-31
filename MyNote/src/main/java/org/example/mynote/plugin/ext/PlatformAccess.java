package org.example.mynote.plugin.ext;

import jakarta.servlet.http.*;
import lombok.RequiredArgsConstructor;
import org.example.mynote.common.*;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.*;
import java.util.concurrent.*;
import static org.example.mynote.plugin.ext.V2Package.require;

@org.springframework.stereotype.Service
@RequiredArgsConstructor
public class PlatformAccess {
    private final ExtensionStore store;
    private final JdbcTemplate db;
    private final HttpServletRequest request;
    private final PluginAccounts accounts;
    record Host(ExtensionStore.Installed item,String install,String pid,String login,String grantedAt) {
        Manifest m(){return item.manifest();}
        V2Package.Plan plan(){return m().platform();}
        String revision(){return String.valueOf(item.revision());}
        PluginAccounts.Scope scope(String binding) {
            var d=plan().services().get(binding);
            require(d!=null,"此安装未绑定该服务");
            return new PluginAccounts.Scope(UserContext.require(),pid,install,item.revision(),login,binding,d.id());
        }
        V2Package.Tool tool(String name) {
            return plan().tools().stream().filter(t->t.id().equals(name)).findFirst().orElseThrow(ExtensionStore::missing);
        }
    }
    Host host(long id,String revision,boolean lock) {
        long user=UserContext.require();
        if (lock) db.queryForList("SELECT revision FROM mn_ext_install WHERE user_id=? AND release_id=? FOR UPDATE",user,id);
        var item=store.installed(user,id);
        require(item.manifest().v2(),"此版本没有平台入口");
        store.check(user,item.manifest());
        var host=db.query("SELECT install_id,plugin_id,granted_at FROM mn_ext_v2_install WHERE user_id=? AND release_id=? AND digest=?",
                (r,n)->new Host(item,r.getString(1),r.getString(2),V2Package.digest(request.getHeader("Authorization")),r.getString(3)),
                user,id,item.manifest().platform().digest()).stream().findFirst().orElseThrow(ExtensionStore::missing);
        require(revision==null || host.revision().equals(revision),"安装已变更，请重新打开");
        return host;
    }
    Host current(long id,String revision) {
        require(revision!=null,"请重新打开插件");
        return host(id,revision,false);
    }

    private record Selection(long user,long release,String login,String revision,String page,UUID account,
                             String consumer,String step,String text,long expires) {}
    private final Map<UUID,Selection> picks=new ConcurrentHashMap<>();
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay=30000)
    public void sweep() {picks.values().removeIf(p->p.expires<System.currentTimeMillis());}
    private void verify(Host h,Selection p) {
        require(p.user==UserContext.require() && p.login.equals(h.login) && p.revision.equals(h.revision()) &&
                p.expires>System.currentTimeMillis() && h.plan().entries().stream().anyMatch(e->
                e.surface().equals("workflow") && e.page().equals(p.page)),"选择已失效，请重新确认");
        var tool=h.plan().pages().get(p.page).tool();
        if (tool!=null && h.tool(tool).connection()!=null) accounts.source(h.scope(h.tool(tool).connection()),p.account);
    }
    UUID select(long id,String revision,String page,UUID account,String consumer,String step,String text) {
        var h=current(id,revision);
        require(picks.size()<256 && text!=null && !text.isBlank() && text.length()<=100000 &&
                consumer!=null && consumer.length()<=64 && V2Package.key(step),"请检查工作流和所选文字（最多 10 万字）");
        var p=new Selection(UserContext.require(),id,h.login,revision,page,account,consumer,step,text,System.currentTimeMillis()+120000);
        verify(h,p);
        UUID ticket=UUID.randomUUID();
        picks.put(ticket,p);
        return ticket;
    }
    public String selected(String ticket,String runtime,String consumer,String step,boolean consume) {
        UUID id;
        try {id=UUID.fromString(ticket);}catch(IllegalArgumentException ex){throw new BizException("选择编号无效");}
        var p=picks.get(id);
        require(p!=null && p.consumer.equals(consumer) && p.step.equals(step) &&
                runtime.equals("pick:"+p.release+":"+p.page),"选择已失效，请重新确认");
        verify(current(p.release,p.revision),p);
        if (consume) require(picks.remove(id,p),"已使用此选择");
        return p.text;
    }
}
