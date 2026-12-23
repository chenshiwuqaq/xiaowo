package org.example.mynote.plugin.ext;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.mynote.common.BizException;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

class JsRunnerTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final JsRunner runner = new JsRunner(mapper);

    @Test void bundledPluginCountsUnicode() throws Exception {
        Path dir = Path.of("runtime/examples");
        String code = Files.readString(dir.resolve("word-count/index.js"));
        try (var zip = new ZipFile(dir.resolve("word-count.zip").toFile())) {
            mapper.readValue(zip.getInputStream(zip.getEntry("manifest.json")), Manifest.class).validate();
            for (String name : new String[]{"manifest.json", "index.js"}) {
                String zipped = new String(zip.getInputStream(zip.getEntry(name)).readAllBytes(), StandardCharsets.UTF_8);
                assertEquals(Files.readString(dir.resolve("word-count").resolve(name)).lines().toList(),
                        zipped.lines().toList());
            }
        }
        runner.validate(code);
        var context = mapper.readTree("{\"args\":{\"term\":\"云\"},\"note\":{\"content\":\"云和云\\n云\"}}");
        var result = runner.run(code,context);
        assertEquals("3", result.at("/ui/rows/0/1").asText());
        assertEquals("2", result.at("/ui/rows/0/2").asText());
    }

    @Test void isolatedPassesWithExplicitData() throws Exception {
        String source = """
                function count(lines) {
                  let n = 0;
                  for (const line of lines) { if (line.length > 1) n++; }
                  return n;
                }
                function run(ctx) {
                  if (!ctx.response) return {request:{method:'POST',path:'/count',body:ctx.args}};
                  const hits = count(ctx.response.lines);
                  const n = (ctx.storage.runs ?? 0) + 1;
                  return {text:String(hits), storage:{runs:n}};
                }
                """;
        var input = mapper.readTree("{\"args\":{\"term\":\"hello\"}}");
        assertEquals("hello",runner.run(source,input).at("/request/body/term").asText());
        var second = mapper.readTree("{\"response\":{\"lines\":[\"\",\"hi\",\"ok\"]},\"storage\":{}}");
        var result = runner.run(source,second);
        assertEquals("2",result.path("text").asText());
        assertEquals(1,result.at("/storage/runs").asInt());
        assertEquals(result,runner.run(source,second));
    }

    @Test void pluginCanImplementAnIndependentHistogram() throws Exception {
        String source = """
                function run(ctx) {
                  const counts = {};
                  for (const word of ctx.args.terms) {
                    counts[word] = (counts[word] ?? 0) + 1;
                  }
                  return {text:JSON.stringify(counts)};
                }
                """;
        var input = mapper.readTree("{\"args\":{\"terms\":[\"small\",\"small\",\"home\"]}}");
        var counts = mapper.readTree(runner.run(source,input).get("text").asText());
        assertEquals(2, counts.path("small").asInt());
        assertEquals(1, counts.path("home").asInt());
    }

    @Test void rejectsUnsupportedGrammarAndLimitsWork() {
        for (String program : new String[]{
                "function run(ctx) { return process; }",
                "function run(ctx) { if (false) import('anything'); return {}; }",
                "function run(ctx) { while (true) {} }",
                "function run(ctx) { return ctx.constructor; }",
                "function run(ctx) { return fetch('anything'); }",
                "async function run(ctx) { return {text:'hello'}; }"
        }) {
            assertThrows(BizException.class, () -> runner.validate(program));
        }
        var context = mapper.createObjectNode();
        assertThrows(BizException.class, () -> runner.run(
                "function run(ctx) { const list=[1]; for (const n of list) list.push(n); return {text:'bad'}; }",context));
        assertThrows(BizException.class, () -> runner.run(
                "function run(ctx) { return {text:ctx.note}; }",context));
    }
}
