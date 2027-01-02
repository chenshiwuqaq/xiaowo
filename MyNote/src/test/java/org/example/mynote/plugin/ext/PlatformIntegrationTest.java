package org.example.mynote.plugin.ext;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.mynote.common.*;
import org.example.mynote.dao.UserDAO;
import org.example.mynote.plugin.*;
import org.example.mynote.dao.AiToolDAO;
import org.example.mynote.dto.AiToolRunDTO;
import org.example.mynote.entity.AiToolDO;
import org.example.mynote.entity.UserDO;
import org.example.mynote.service.NoteService;
import org.example.mynote.service.QqMailbox;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.*;
import org.springframework.web.context.request.*;
import java.io.*;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.util.*;
import java.util.zip.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties={
        "mynote.upload.dir=target/platform-images","spring.datasource.url=jdbc:h2:mem:platform;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver","spring.datasource.password=","spring.datasource.username=sa",
        "spring.sql.init.mode=never","spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop","mynote.jwt.secret=isolated-jwt-test-fixture-000000000000000",
        "mynote.crypto.aes-key=isolated-test-fixture","XIAOWO_PLUGIN_V2=all"})
class PlatformIntegrationTest {
    @Autowired PluginStore plugins;
    @Autowired AiToolDAO tools;
    @Autowired AiToolRegistry runner;
    @Autowired ExtensionStore store;
    @Autowired ServiceRegistry services;
    @Autowired PlatformController controller;
    @Autowired ExtensionController extensions;
    @org.springframework.boot.test.mock.mockito.MockBean QqMailbox mail;
    @Autowired Packages packages;
    @Autowired JdbcTemplate db;
    @Autowired UserDAO users;
    @Autowired NoteService notes;
    @Autowired ObjectMapper json;

    private long user(String account) {
        var u=new UserDO();
        u.setAccount(account);u.setUsername("tester");u.setPassword("fixture");
        u.setCreateTime(LocalDateTime.now());u.setUpdateTime(u.getCreateTime());
        u.setStatus(1);u.setDailyGoal(1000);u.setFontSize(16);
        return users.save(u).getId();
    }
    private static byte[] zip(Map<String,String> files) throws IOException {
        var out=new ByteArrayOutputStream();
        try(var zip=new ZipOutputStream(out)) {
            for(var entry:files.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        }
        return out.toByteArray();
    }
    @AfterEach void after(){UserContext.clear();}
    private void migrate(String... names) throws IOException {
        for(var name:names) {
            var sql=Files.readString(Path.of("sql",name+".sql")).replace(" CHARACTER SET ascii","").replace(" COLLATE ascii_bin","")
                    .replace(" ENGINE=InnoDB DEFAULT CHARSET=utf8mb4","");
            for(var statement:sql.split(";")) if(!statement.isBlank()) db.execute(statement);
        }
    }
    private long root() {
        return db.queryForList("select id from mn_user where account='root'",Long.class)
                .stream().findFirst().orElseGet(()->user("root"));
    }
    private void login(String token) {
        var request=new MockHttpServletRequest();
        request.addHeader("Authorization","Bearer "+token);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }
    private Result<List<ExtensionStore.Listing>> windows() {
        return extensions.windows(new MockHttpServletResponse());
    }
    @Test void rememberedMailboxAndWindowAreScopedAndRevocable() throws Exception {
        migrate("10_extensions","11_plugin_composition");
        root();
        long u=user("mailuser"),other=user("mailother");
        UserContext.set(u);
        login("device-a");
        var r=store.catalog(u).stream().filter(x->x.manifest().id().equals("qq-mail")).findFirst().orElseThrow();
        long id=r.id();
        var m=r.manifest();
        store.install(u,id,m.permissions(),m.platform().digest());
        extensions.window(id,new ExtensionController.Window(true));
        assertEquals(id,windows().getData().get(0).id());
        var input=new PlatformController.Connection();
        input.revision=controller.status(id).getData().revision();
        input.binding="mail";
        input.action="connect";
        input.account="sample@qq.com";
        input.secret="fixtureOnly12345";
        when(mail.connect(input.account,input.secret)).thenAnswer(inv->new QqMailbox.Page(UUID.randomUUID(),0,List.of()));
        controller.connection(id,input);
        var initial=controller.status(id).getData();
        assertNull(initial.remembered().get("mail").id());
        input.action="disconnect";
        input.id=initial.connections().get("mail").current();
        controller.connection(id,input);
        input.id=null;
        input.action="connect";
        input.remember=true;
        controller.connection(id,input);
        var saved=controller.status(id).getData();
        var first=saved.connections().get("mail").current();
        var key=saved.remembered().get("mail").id();
        assertNotNull(key);
        String encrypted=db.queryForObject("select spec from mn_plugin_argument where user_id=? and tool_key like ':v2:login:%'",String.class,u);
        for(String data:List.of(encrypted,json.writeValueAsString(saved),json.writeValueAsString(windows()))) {
            assertFalse(data.contains(input.account));
            assertFalse(data.contains(input.secret));
        }
        input.action="resume";
        input.id=key;
        input.account=input.secret=null;
        UserContext.set(other);
        assertTrue(windows().getData().isEmpty());
        assertThrows(BizException.class,()->controller.connection(id,input));
        UserContext.set(u);
        login("device-b");
        assertNull(controller.status(id).getData().connections().get("mail").current());
        controller.connection(id,input);
        controller.connection(id,input);
        verify(mail,times(3)).connect("sample@qq.com","fixtureOnly12345");
        var second=controller.status(id).getData().connections().get("mail").current();
        assertNotNull(second);
        assertNotEquals(first,second);
        extensions.window(id,new ExtensionController.Window(false));
        assertTrue(windows().getData().isEmpty());
        assertEquals(key,controller.status(id).getData().remembered().get("mail").id());
        input.action="forget";
        controller.connection(id,input);
        login("device-a");
        assertNull(controller.status(id).getData().connections().get("mail").current());
        input.action="resume";
        assertThrows(BizException.class,()->controller.connection(id,input));
        input.id=null;
        input.action="connect";
        input.account="sample@qq.com";
        input.secret="fixtureOnly12345";
        controller.connection(id,input);
        input.id=controller.status(id).getData().remembered().get("mail").id();
        login("device-c");
        input.action="resume";
        when(mail.connect(input.account,input.secret)).thenThrow(new BizException(ResultCode.LOGIN_FAILED));
        assertThrows(BizException.class,()->controller.connection(id,input));
        assertTrue(controller.status(id).getData().remembered().get("mail").invalid());
        assertThrows(BizException.class,()->controller.connection(id,input));
        verify(mail,times(5)).connect("sample@qq.com","fixtureOnly12345");
        extensions.window(id,new ExtensionController.Window(true));
        store.enable(u,id,false);
        assertTrue(windows().getData().isEmpty());
        store.enable(u,id,true);
        assertTrue(windows().getData().isEmpty());
        store.uninstall(u,id);
        assertEquals(0,db.queryForObject("select count(*) from mn_plugin_argument where user_id=?",Integer.class,u));
    }
    @Test void installAndWrite() throws Exception {
        migrate("10_extensions","11_plugin_composition");
        long author=root(),user=user("newuser");
        UserContext.set(user);
        var request=new MockHttpServletRequest();
        request.addHeader("Authorization","Bearer test-only");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        var releases=store.catalog(user);
        assertEquals(3,releases.size());
        for(var release:releases) {
            var data=packages.download(user,release.id());
            var inspected=packages.inspect(user,new MockMultipartFile("file",data));
            assertEquals(release.manifest().platform().digest(),inspected.platform().digest());
        }
        var r=releases.stream().filter(x->x.manifest().id().equals("qq-files")).findFirst().orElseThrow();
        long id=r.id();
        var m=r.manifest();
        assertThrows(BizException.class,()->store.install(user,id,Set.of(),m.platform().digest()));
        assertThrows(BizException.class,()->store.install(user,id,m.permissions(),"stale"));
        store.install(user,id,m.permissions(),m.platform().digest());
        var rev=controller.status(id).getData().revision();
        assertTrue(notes.list(null,null,null).isEmpty());
        var doc=zip(Map.of("word/document.xml","<document><p><t>测试文档</t></p></document>"));
        assertThrows(BizException.class,()->controller.parse(id,new PlatformController.Document(rev,"files","docx",doc,false)));
        assertEquals("测试文档",controller.parse(id,new PlatformController.Document(rev,"files","docx",doc,true)).getData());
        var write=new PlatformController.Write(rev,"save",null,UUID.randomUUID(),"src","笔记","正文",0L,null,null,false);
        long note=controller.save(id,write).getData().noteId();
        assertEquals(note,controller.save(id,write).getData().noteId());
        assertEquals(1,notes.list(null,null,null).size());
        assertThrows(BizException.class,()->controller.save(id,new PlatformController.Write(rev,"save",null,write.operation(),"src","修改","正文",0L,null,null,false)));
        assertTrue(controller.save(id,new PlatformController.Write(rev,"save",null,UUID.randomUUID(),"src","笔记","正文",0L,null,null,false)).getData().duplicate());
        var append=new PlatformController.Write(rev,"append",null,UUID.randomUUID(),"other","笔记","追加",0L,note,notes.detail(note).getRevision(),false);
        controller.save(id,append);
        assertEquals("正文\n\n追加",notes.detail(note).getContent());
        assertThrows(BizException.class,()->controller.save(id,new PlatformController.Write(rev,"append",null,UUID.randomUUID(),"more","笔记","追",0L,note,append.baseRev(),false)));
        // Adding the dedicated tables must not invalidate outstanding retries.
        assertEquals(5,db.queryForObject("select count(*) from mn_plugin_argument",Integer.class));
        migrate("14_plugin_platform");
        assertEquals(note,controller.save(id,write).getData().noteId());
        var tool=new AiToolDO();
        tool.setUserId(user);tool.setEnabled(true);tool.setName("导入");tool.setToolId("importer");
        tool.setRenderType("text");tool.setSystemPrompt(PluginSpec.FLOW);
        var row=tools.save(tool).getId();
        var pick=new PluginSpec.Step("pick","call",null,null,new PluginSpec.Target(r.pluginId(),"pick-files",2,"选择文件"),Map.of());
        var trim=new PluginSpec.Step("trim","trim",null,null,null,Map.of("text","step.pick.text"));
        var spec=new PluginSpec(1,null,null,null,List.of(pick,trim),null,null);
        plugins.put("T",user,row,new PluginStore.Definition("consumer",null,null,spec));
        var requestFlow=new AiToolRunDTO();
        requestFlow.setId("user:importer");requestFlow.setNoteId(note);requestFlow.setParams(Map.of());
        assertEquals("required",runner.run(user,requestFlow).getRenderType());
        var ticket=controller.pick(id,new PlatformController.Pick(rev,"files",null,"consumer","pick","样例\n\n文字")).getData();
        requestFlow.setParams(Map.of("picks",Map.of("pick",ticket.toString())));
        var result=runner.run(user,requestFlow);
        assertEquals("样例\n文字",json.valueToTree(result.getData()).path("text").asText());
        assertThrows(BizException.class,()->runner.run(user,requestFlow));
        assertEquals(0,db.queryForObject("select count(*) from mn_plugin_result",Integer.class));
        UserContext.set(author);
        assertThrows(BizException.class,()->controller.save(id,write));
        UserContext.set(user);
        store.enable(user,id,false);
        assertThrows(BizException.class,()->controller.save(id,write));
        store.enable(user,id,true);
        assertThrows(BizException.class,()->controller.save(id,write));
        store.uninstall(user,id);
        assertEquals("笔记",notes.detail(note).getTitle());
        assertEquals(0,db.queryForObject("select count(*) from mn_plugin_argument",Integer.class));
        store.install(user,id,m.permissions(),m.platform().digest());
        String fresh=controller.status(id).getData().revision();
        var second=new PlatformController.Write(fresh,"save",null,write.operation(),"src","新笔记","正文",0L,null,null,false);
        long another=controller.save(id,second).getData().noteId();
        assertNotEquals(note,another);
        assertEquals(another,controller.save(id,second).getData().noteId());
        assertEquals(1,db.queryForObject("select count(*) from mn_ext_v2_write",Integer.class));
        store.uninstall(user,id);
        assertEquals(0,db.queryForObject("select count(*) from mn_ext_v2_write",Integer.class));
    }
    @Test void authorPackageAndUnknownCapability() throws Exception {
        var files=new HashMap<String,String>();
        for(String name:List.of("manifest.json","pages/files.json"))
            files.put(name,Files.readString(Path.of("src/main/resources/platform/csv-import",name)));
        var manifest=new V2Package(json,files,services).compile();
        assertTrue(manifest.v2());
        files.put("pages/files.json","{\"type\":\"script\",\"title\":\"test\"}");
        assertThrows(BizException.class,()->new V2Package(json,files,services).compile());
        files.put("manifest.json",files.get("manifest.json").replace("files.select","admin"));
        assertThrows(BizException.class,()->new V2Package(json,files,services).compile());
    }
    @Test void callbackBoundToBrowserAndLogin() {
        var registry=mock(ServiceRegistry.class);
        var config=new ServiceRegistry.Config("svc",1,"test","https://test.invalid","session","oauth",null,null,
                Map.of(),Map.of(),"x","https://provider.invalid/oauth","client","https://test.invalid/api/auth/plugin-return","read");
        when(registry.config("svc")).thenReturn(config);
        when(registry.dispatch(eq("svc"),eq("connect"),anyString(),anyString(),any())).thenReturn(
                json.createObjectNode().put("handle",UUID.randomUUID().toString()).put("account","test"));
        var accounts=new PluginAccounts(registry,json);
        var a=new PluginAccounts.Scope(1,"p","i",1,"login","key","svc");
        var b=new PluginAccounts.Scope(1,"p","i",1,"other","key","svc");
        var start=accounts.begin(a,false);
        assertTrue(accounts.redirect(start,"browser").url().contains("code_challenge_method=S256"));
        assertThrows(BizException.class,()->accounts.redirect(start,"browser"));
        assertThrows(BizException.class,()->accounts.callback(start,"other","code","https://provider.invalid"));
        assertThrows(BizException.class,()->accounts.callback(start,"browser","code","https://other.invalid"));
        accounts.callback(start,"browser","code","https://provider.invalid");
        assertThrows(BizException.class,()->accounts.callback(start,"browser","code","https://provider.invalid"));
        assertThrows(BizException.class,()->accounts.finish(b,start));
        assertTrue(accounts.finish(a,start));
        assertThrows(BizException.class,()->accounts.finish(a,start));
    }
    @Test void isolateAndRevoke() {
        var registry=mock(ServiceRegistry.class);
        var adapter=mock(ServiceRegistry.Adapter.class);
        var config=services.config("qq-mail-reader");
        when(registry.adapter("svc")).thenReturn(adapter);
        when(registry.config("svc")).thenReturn(config);

        when(adapter.connect(anyString(),anyString())).thenAnswer(x->UUID.randomUUID());
        var accounts=new PluginAccounts(registry,json);
        var a=new PluginAccounts.Scope(1,"p","i",1,"login","key","svc");
        var b=new PluginAccounts.Scope(2,"p","i",1,"login","key","svc");
        accounts.connect(a,"alice","test");
        accounts.connect(b,"bob","test");
        var id=accounts.state(a).current();
        assertNotNull(id);
        assertThrows(BizException.class,()->accounts.source(b,id));
        accounts.connect(a,"carol","test");
        assertThrows(BizException.class,()->accounts.source(a,id));
        accounts.select(a,id);
        assertNotNull(accounts.source(a,id));
        accounts.clear(1,"p");
        assertThrows(BizException.class,()->accounts.source(a,id));
        assertNotNull(accounts.state(b).current());
    }
}
