package org.example.mynote.plugin.ext;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.example.mynote.common.BizException;
import org.example.mynote.common.ResultCode;
import org.example.mynote.util.AesUtil;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import static org.example.mynote.plugin.ext.V2Package.require;

/** Only host adapters can opt in. Neither the credentials nor their ciphertext are API results. */
@Service
@RequiredArgsConstructor
class PluginMemory {
    private final PlatformStorage storage;
    private final PlatformAccess access;
    private final PluginAccounts accounts;
    private final ServiceRegistry services;
    private final AesUtil aes;
    private final ObjectMapper json;
    private final TransactionTemplate transactions;
    private final Set<PluginAccounts.Scope> connecting=ConcurrentHashMap.newKeySet();

    record View(UUID id,String label,boolean invalid) {}
    private record Entry(UUID id,String label,String ciphertext,boolean invalid) {}
    private record Credentials(String owner,String account,String secret) {}

    private boolean supported(PluginAccounts.Scope scope) {
        var adapter=services.adapter(scope.service());
        return adapter!=null && adapter.canRemember() && "secretForm".equals(services.config(scope.service()).auth());
    }
    private String key(PluginAccounts.Scope scope) {
        return ":v2:login:"+V2Package.digest(scope.binding()).substring(0,48);
    }
    private String owner(PluginAccounts.Scope scope,UUID id) {
        return String.join("|","plugin-account",Long.toString(scope.user()),scope.plugin(),scope.install(),
                scope.binding(),scope.service(),id.toString());
    }
    private Entry read(PluginAccounts.Scope scope) {
        return storage.read(scope.user(),scope.plugin(),key(scope),Entry.class).orElse(null);
    }
    View view(PluginAccounts.Scope scope) {
        if(!supported(scope))return null;
        var entry=read(scope);
        return entry==null ? new View(null,null,false) : new View(entry.id,entry.label,entry.invalid);
    }
    private Entry expected(PluginAccounts.Scope scope,UUID id) {
        require(supported(scope),"该服务不支持记住账号");
        var entry=read(scope);
        require(Objects.equals(entry==null?null:entry.id,id),"已保存的账号已变化，请刷新后重试");
        return entry;
    }
    private Credentials decrypt(PluginAccounts.Scope scope,Entry entry) {
        String plain=aes.decrypt(entry.ciphertext);
        if(plain!=null)try {
            var data=json.readValue(plain,Credentials.class);
            if(data!=null && owner(scope,entry.id).equals(data.owner))return data;
        } catch(JsonProcessingException ignored) { /* Never include credential input in exceptions. */ }
        throw new BizException(ResultCode.FORBIDDEN,"无法读取已保存的账号，请忘记后重新连接");
    }
    private String encrypt(Credentials data) {
        try {return aes.encrypt(json.writeValueAsString(data));}
        catch(JsonProcessingException e){throw new BizException("无法保存连接，请稍后重试");}
    }
    private void lock(PluginAccounts.Scope scope,long release) {
        var host=access.host(release,Long.toString(scope.revision()),true);
        require(scope.equals(host.scope(scope.binding())),"插件授权已变化，请重新打开");
    }
    void forget(long release,PluginAccounts.Scope scope,UUID id) {
        require(id!=null,"请选择要忘记的账号");
        transactions.executeWithoutResult(tx->{
            lock(scope,release);
            expected(scope,id);
            storage.remove(scope.user(),scope.plugin(),key(scope));
        });
        accounts.forget(scope,id);
    }

    void connect(long release,PluginAccounts.Scope scope,UUID previous,String account,String secret,boolean resume) {
        require(connecting.add(scope),"正在连接，请稍后重试");
        try {
            var old=expected(scope,previous);
            UUID savedId=resume?previous:UUID.randomUUID();
            if(resume) {
                require(old!=null && !old.invalid,"请重新填写授权信息");
                var state=accounts.state(scope);
                if(state.current()!=null) {
                    require(state.accounts().stream().anyMatch(a->a.id().equals(state.current()) && savedId.equals(a.savedId())),
                            "当前账号已变化，请刷新");
                    return;
                }
            }
            var data=resume?decrypt(scope,old):new Credentials(owner(scope,savedId),account,secret);
            PluginAccounts.Account connected;
            try {
                connected=accounts.connect(scope,data.account,data.secret,savedId);
            } catch(BizException e) {
                if(resume && e.getCode().equals(ResultCode.LOGIN_FAILED.getCode())) {
                    transactions.executeWithoutResult(tx->{
                        lock(scope,release);
                        expected(scope,previous);
                        storage.put(scope.user(),scope.plugin(),key(scope),new Entry(previous,old.label,old.ciphertext,true));
                    });
                }
                throw e;
            }
            // Do not hold a database lock during IMAP login. Recheck both installation and
            // saved account afterwards, including a concurrent forget from another device.
            try {
                transactions.executeWithoutResult(tx->{
                    lock(scope,release);
                    var current=expected(scope,previous);
                    if(resume) require(!current.invalid,"请重新填写授权信息");
                    else storage.put(scope.user(),scope.plugin(),key(scope),
                            new Entry(savedId,connected.label(),encrypt(data),false));
                });
            } catch(RuntimeException e) {
                accounts.disconnect(scope,connected.id());
                throw e;
            }
            if(!resume && old!=null)accounts.forget(scope,old.id);
        } finally {connecting.remove(scope);}
    }
}
