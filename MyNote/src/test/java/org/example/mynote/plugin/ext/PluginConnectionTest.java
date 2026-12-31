package org.example.mynote.plugin.ext;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import org.example.mynote.common.BizException;
import org.example.mynote.config.WebConfig;
import org.example.mynote.service.QqMailbox;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class PluginConnectionTest {
    private final ObjectMapper json=new ObjectMapper();
    private final ServiceRegistry registry=mock(ServiceRegistry.class);
    private final PluginAccounts accounts=new PluginAccounts(registry,json);
    private static final String ORIGIN="https://provider.invalid";
    private static final String RETURN="https://site.invalid/api/auth/plugin-return";

    private PluginAccounts.Scope scope(long user,String login,String service) {
        return new PluginAccounts.Scope(user,"plugin","install-"+user,1,login,"binding",service);
    }

    @Test void switchedMailboxDropsLateMessageWithoutRevokingEitherAccount() {
        var mail=mock(QqMailbox.class);
        var reader=new MailAdapter(mail,json);
        when(registry.adapter(reader.id())).thenReturn(reader);
        when(registry.config(reader.id())).thenReturn(new ServiceRegistry.Config(reader.id(),1,"mail","imaps://imap.qq.com:993",
                "session","secretForm",null,null,Map.of(),Map.of(),null,null,null,null,null));
        var web=scope(1,"web",reader.id());
        var desktop=scope(2,"desktop",reader.id());
        var first=UUID.randomUUID();
        var second=UUID.randomUUID();
        var other=UUID.randomUUID();
        when(mail.connect(anyString(),anyString())).thenReturn(new QqMailbox.Page(first,1,List.of()),
                new QqMailbox.Page(second,1,List.of()),new QqMailbox.Page(other,1,List.of()));
        accounts.connect(web,"a@example.invalid","fixture");
        var a=accounts.state(web).current();
        accounts.connect(web,"b@example.invalid","fixture");
        var b=accounts.state(web).current();
        accounts.connect(desktop,"c@example.invalid","fixture");
        var c=accounts.state(desktop).current();
        var args=json.createObjectNode().put("uid",1);
        when(mail.message(second,1)).thenAnswer(invocation->{
            accounts.select(web,a);
            return "late";
        });
        when(mail.message(first,1)).thenReturn("first");
        when(mail.message(other,1)).thenReturn("other");
        assertThrows(BizException.class,()->accounts.call(desktop,a,"get",args));
        assertThrows(BizException.class,()->accounts.call(web,b,"get",args));
        assertEquals(2,accounts.state(web).accounts().size());
        assertEquals("first",accounts.call(web,a,"get",args).path("body").asText());
        assertEquals("other",accounts.call(desktop,c,"get",args).path("body").asText());
        accounts.select(web,b);
        accounts.disconnect(web,b);
        verify(mail).close(second);
        assertThrows(BizException.class,()->accounts.call(web,b,"get",args));
        assertEquals(c,accounts.state(desktop).current());
    }

    private MockMvc browser() {
        when(registry.callbackOrigins()).thenReturn(Set.of(ORIGIN));
        when(registry.config("svc")).thenReturn(new ServiceRegistry.Config("svc",1,"operator","https://service.invalid",
                "session","oauth",null,null,Map.of(),Map.of(),"unused",ORIGIN+"/authorize","client",RETURN,"read"));
        return MockMvcBuilders.standaloneSetup(new PluginRedirect(accounts))
                .addFilters(new WebConfig(null,null).corsFilter(registry)).build();
    }

    private Cookie start(MockMvc mvc,UUID id) throws Exception {
        var result=mvc.perform(get("/api/auth/plugin-start/"+id).secure(true))
                .andExpect(status().isSeeOther()).andReturn().getResponse();
        var cookie=result.getHeader(HttpHeaders.SET_COOKIE);
        assertNotNull(cookie);
        assertTrue(cookie.contains("Secure") && cookie.contains("HttpOnly") && cookie.contains("SameSite=None"));
        var uri=UriComponentsBuilder.fromUriString(result.getRedirectedUrl()).build().getQueryParams();
        assertEquals(id.toString(),uri.getFirst("state"));
        assertEquals("form_post",uri.getFirst("response_mode"));
        assertEquals("S256",uri.getFirst("code_challenge_method"));
        var pair=cookie.split(";",2)[0].split("=",2);
        return new Cookie(pair[0],pair[1]);
    }

    @Test void denialEndsOnlyItsOwnFlowAndNeverEchoesProviderDetails() throws Exception {
        var mvc=browser();
        var owner=scope(1,"web","svc");
        var id=accounts.begin(owner,false);
        var cookie=start(mvc,id);
        mvc.perform(post(RETURN).cookie(cookie).header("Origin","https://other.invalid")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).param("state",id.toString()).param("code","fixture"))
                .andExpect(status().isForbidden());
        mvc.perform(post(RETURN).header("Origin",ORIGIN)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).param("state",id.toString()).param("error","denied"))
                .andExpect(status().isBadRequest());
        assertFalse(accounts.finish(owner,id));
        mvc.perform(post(RETURN).cookie(cookie).header("Origin",ORIGIN)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).param("state",id.toString()).param("error","denied"))
                .andExpect(status().isOk()).andExpect(content().string("授权未完成，请返回栖迟重新尝试。"));
        assertThrows(BizException.class,()->accounts.finish(owner,id));
        assertNull(accounts.state(owner).current());
    }

    @Test void simultaneousWebAndDesktopGrantsInOneBrowser() throws Exception {
        var mvc=browser();
        var web=scope(1,"web","svc");
        var desktop=scope(1,"desktop","svc");
        var first=accounts.begin(web,false);
        var second=accounts.begin(desktop,false);
        assertFalse(accounts.finish(web,first));
        assertThrows(BizException.class,()->accounts.finish(desktop,first));
        var a=start(mvc,first);
        var b=start(mvc,second);
        assertNotEquals(a.getName(),b.getName());
        for (var id:List.of(second,first)) {
            String code="fixture-"+id;
            mvc.perform(post(RETURN).cookie(a,b).header("Origin",ORIGIN)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED).param("state",id.toString()).param("code",code))
                    .andExpect(status().isOk()).andExpect(header().string(HttpHeaders.CACHE_CONTROL,"no-store"))
                    .andExpect(content().string(org.hamcrest.Matchers.containsString("授权完成")));
            var owner=id.equals(first)?web:desktop;
            assertThrows(BizException.class,()->accounts.finish(owner==web?desktop:web,id));
            doAnswer(invocation->{
                        com.fasterxml.jackson.databind.JsonNode args=invocation.getArgument(4);
                        assertEquals(code,args.path("code").asText());
                        assertEquals(RETURN,args.path("redirectUri").asText());
                        return json.createObjectNode().put("account","fixture").put("handle",UUID.randomUUID().toString());
                    }).when(registry).dispatch(eq("svc"),eq("connect"),eq("install-1"),eq("-"),any());
            assertTrue(accounts.finish(owner,id));
            assertThrows(BizException.class,()->accounts.finish(owner,id));
        }
        assertNotEquals(accounts.state(web).current(),accounts.state(desktop).current());
    }
}
