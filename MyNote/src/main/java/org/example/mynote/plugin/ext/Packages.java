package org.example.mynote.plugin.ext;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import lombok.RequiredArgsConstructor;
import org.example.mynote.common.BizException;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;

@Service
@RequiredArgsConstructor
public class Packages {
    private static final int LIMIT = 512 * 1024;
    private final ExtensionStore store;
    private final ObjectMapper json;
    private final RemoteTools remote;
    private final JsRunner js;

    @org.springframework.beans.factory.annotation.Autowired
    private ServiceRegistry services;

    public Manifest inspect(long user,MultipartFile file) { return parse(user,file,false); }
    public void upload(long user, MultipartFile file) {parse(user,file,true);}
    private Manifest parse(long user, MultipartFile file,boolean save) {
        if (file.isEmpty() || file.getSize()>LIMIT) throw new BizException("请上传 512 KiB 以内的插件 ZIP");
        Map<String,String> files = new HashMap<>();
        try (var zip = new ZipInputStream(file.getInputStream())) {
            int remaining = LIMIT;
            for (ZipEntry entry; (entry=zip.getNextEntry())!=null;) {
                String name = entry.getName();
                if (entry.isDirectory() && Set.of("pages/","tools/").contains(name)) {
                    if (zip.read()!=-1) throw new BizException("目录条目不能包含数据");
                    continue;
                }
                if (files.size()>=66 || !Set.of("manifest.json","index.js").contains(name) &&
                        !name.matches("(pages|tools)/[a-zA-Z0-9_-]{1,64}[.]json") || files.containsKey(name))
                    throw new BizException("压缩包仅支持清单、index.js 和 pages、tools 下的 JSON，不能重复");
                byte[] bytes = zip.readNBytes(remaining+1);
                remaining -= bytes.length;
                if (remaining<0) throw new BizException("解压后文件不能超过 512 KiB");
                files.put(name,StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
            }
            if (!files.containsKey("manifest.json")) throw new BizException("未找到 manifest.json");
            JsonNode raw=json.readTree(files.get("manifest.json"));
            if (raw!=null && raw.has("schemaVersion")) {
                store.requirePilot(user);
                var m=new V2Package(json,files,services).compile();
                if (files.containsKey("index.js")) js.validate(files.get("index.js"));
                if (save) store.create(user,m,store.encode(files));
                return m;
            }
            if (!save || files.keySet().stream().anyMatch(k->k.contains("/"))) throw new BizException("请选择 V2 插件包");
            var m = json.readerFor(Manifest.class).with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .<Manifest>readValue(files.get("manifest.json"));
            if (m == null) throw new BizException("清单不能为空");
            if ("mcp".equals(m.runtime())) {
                if (files.containsKey("index.js")) throw new BizException("MCP 插件只需清单");
                register(user,m);
            } else {
                validate(m);
                String source = files.get("index.js");
                if (source == null || source.isBlank()) throw new BizException("缺少 index.js");
                js.validate(source);
                store.create(user,m,source);
            }
            return m;
        } catch (IOException | IllegalArgumentException ex) {
            throw new BizException("ZIP 或 UTF-8 清单格式有误，请检查字段与编码");
        }
    }

    private void validate(Manifest manifest) {
        manifest.validate();
        if (store.encode(manifest).getBytes(StandardCharsets.UTF_8).length > 65536) throw new BizException("清单超过 64 KiB");
        if (manifest.allows("network")) remote.checkEndpoint(manifest.endpoint());
    }

    List<Manifest.Tool> discover(String endpoint) {
        List<Manifest.Tool> list = new ArrayList<>();
        for (var t : remote.discover(endpoint))
            list.add(new Manifest.Tool(t.get("name").asText(),t.path("description").asText(""),t.get("inputSchema"),t.get("outputSchema"),List.of()));
        return list;
    }

    void register(long user, Manifest manifest) {
        validate(manifest);
        if (!"mcp".equals(manifest.runtime())) throw new BizException("请选择 MCP");
        var actual = discover(manifest.endpoint());
        verify(manifest,actual);
        store.create(user,manifest.portable(),null);
    }

    static void verify(Manifest m,List<Manifest.Tool> actual) {
        for (var t:m.tools()) if (actual.stream().noneMatch(a->a.name().equals(t.name()) && Manifest.portableSchema(a.inputSchema()).equals(Manifest.portableSchema(t.inputSchema()))
                && (t.outputSchema()==null || Manifest.portableSchema(t.outputSchema()).equals(Manifest.portableSchema(a.outputSchema())))))
            throw new BizException("远程工具定义不匹配，请重新发现："+t.name());
    }

    byte[] download(long user,long id) {
        var item = store.download(user,id);
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            if (item.manifest().v2()) {
                var files=json.readTree(item.source());
                for (var it=files.fields();it.hasNext();) {
                    var e=it.next();
                    zip.putNextEntry(new ZipEntry(e.getKey()));
                    zip.write(e.getValue().asText().getBytes(StandardCharsets.UTF_8));
                }
                zip.finish();
                return bytes.toByteArray();
            }
            zip.putNextEntry(new ZipEntry("manifest.json"));
            zip.write(json.writeValueAsBytes(item.manifest().portable()));
            if (item.source()!=null) {
                zip.putNextEntry(new ZipEntry("index.js"));
                zip.write(item.source().getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException ex) { throw new BizException("无法导出插件"); }
        return bytes.toByteArray();
    }
}
