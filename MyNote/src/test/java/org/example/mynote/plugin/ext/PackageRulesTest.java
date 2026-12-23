package org.example.mynote.plugin.ext;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.mynote.common.BizException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PackageRulesTest {
    private final ObjectMapper json = new ObjectMapper();
    private final ExtensionStore store = mock(ExtensionStore.class);
    private final JsRunner js = mock(JsRunner.class);
    private final RemoteTools remote = mock(RemoteTools.class);
    private final Packages packages = new Packages(store,json,remote,js);

    private MockMultipartFile zip(String name, String text) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new ZipOutputStream(bytes)) {
            out.putNextEntry(new ZipEntry(name));
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
        return new MockMultipartFile("file",bytes.toByteArray());
    }

    @Test void rejectsUnknownFilesAndOversizedContents() {
        assertThrows(BizException.class, () -> packages.upload(1,zip("src/index.js","function run(ctx) {}")));
        assertThrows(BizException.class, () -> packages.upload(1,zip("index.js","a".repeat(524289))));
        verifyNoInteractions(store,js,remote);
    }

    @Test void malformedManifestIsNeverExecuted() {
        assertThrows(BizException.class, () -> packages.upload(1,zip("manifest.json","{\"name\":\"one\",\"name\":\"two\"}")));
        assertThrows(BizException.class, () -> packages.upload(1,zip("manifest.json","null")));
        verifyNoInteractions(store,js,remote);
    }

    @Test void versionAndPermissionRules() throws Exception {
        var tool = new Manifest.Tool("read","read",json.readTree("{\"type\":\"object\"}"));
        var tools = List.of(tool);
        new Manifest("ok","name","","1.0.0","js",Set.of(),null,tools).validate();
        assertThrows(BizException.class, () -> new Manifest("ok","name","","1.0","js",Set.of(),null,tools).validate());
        assertThrows(BizException.class, () -> new Manifest("ok","name","","1.0.0","js",Set.of("admin"),null,tools).validate());
        assertThrows(BizException.class, () -> new Manifest("ok","name","","1.0.0","mcp",Set.of(),null,tools).validate());
        assertThrows(BizException.class, () -> new Manifest("ok","name","","1.0.0","js",Set.of(),null,List.of(tool,tool)).validate());
    }

    @Test void validatesNestedInputsAndRanges() throws Exception {
        var schema = json.readTree("""
                {"type":"object","required":["rows"],"properties":{
                  "rows":{"type":"array","minItems":1,"items":{"type":"integer","minimum":1,"maximum":3}}}}
                """);
        Arguments.checkSchema(schema);
        Arguments.validate(schema,json.readTree("{\"rows\":[1,3]}"));
        for (String value : List.of("{}", "{\"rows\":[]}", "{\"rows\":[0]}", "{\"rows\":[2.5]}", "{\"rows\":[3],\"extra\":0}"))
            assertThrows(BizException.class, () -> Arguments.validate(schema,json.readTree(value)));
    }

    @Test void unsupportedSchemasFailBeforePublication() {
        for (String value : List.of("{\"type\":\"string\"}", "{\"type\":\"object\",\"oneOf\":[]}",
                "{\"type\":\"object\",\"required\":[\"x\"]}", "{\"type\":\"object\",\"maxItems\":\"ten\"}"))
            assertThrows(BizException.class, () -> Arguments.checkSchema(json.readTree(value)));
    }
}
