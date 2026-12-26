package org.example.mynote.plugin;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.mynote.ai.OpenAiClient.Message;
import org.example.mynote.common.BizException;
import org.example.mynote.common.ResultCode;
import org.example.mynote.plugin.builtin.FeishuTool;

import java.util.*;
import java.util.stream.Collectors;

/** XW/1 is a bounded text pipeline. No dynamic Java calls, loops or arbitrary URLs. */
public record Workflow(String source, List<Step> steps, boolean model, boolean outbound) {
    record Step(String op, String arg) {}
    private static final Set<String> SOURCES = Set.of("note", "selection", "tasks", "outline", "references", "knowledge");
    private static final Set<String> SIMPLE = Set.of("trim", "unique", "sort", "reverse", "number", "feishu");
    private static final Set<String> ARGS = Set.of("keep", "drop", "starts", "prefix", "heading", "take", "ai");

    public static Workflow parse(String code) {
        if (code == null || !code.stripLeading().startsWith("#!xw")) return null;
        if (code.length() > 8192) throw error("脚本最多 8192 字符");
        List<String> lines = code.strip().lines().map(String::strip).filter(s -> !s.isEmpty()).toList();
        if (!lines.get(0).equals("#!xw/1")) throw error("仅支持 #!xw/1");
        if (lines.size() < 2 || !SOURCES.contains(lines.get(1)))
            throw error("第二行应为 note、selection、tasks、outline、references 或 knowledge");
        if (lines.size() > 26) throw error("最多 24 个处理步骤");
        boolean model = false, outbound = false;
        List<Step> steps = new ArrayList<>();
        for (int i = 2; i < lines.size(); i++) {
            String[] parts = lines.get(i).split("\\s+", 2);
            String op = parts[0], arg = parts.length == 2 ? parts[1] : "";
            if (outbound || !(arg.isEmpty() ? SIMPLE : ARGS).contains(op))
                throw error("第 " + (i + 1) + " 行指令或参数错误，发送必须在最后");
            if (op.equals("take") && !arg.matches("[1-9][0-9]{0,3}")) throw error("take 接受 1 至 9999");
            if (op.equals("ai")) {
                if (model) throw error("每次运行只允许一个 ai 步骤");
                model = true;
            }
            if (op.equals("feishu")) {
                if (model || Set.of("knowledge", "references").contains(lines.get(1)))
                    throw error("发送只接受可重复预览的本地数据源，不可与 ai 混用");
                outbound = true;
            }
            steps.add(new Step(op, arg));
        }
        return new Workflow(lines.get(1), List.copyOf(steps), model, outbound);
    }

    public AiToolResult execute(AiToolContext ctx, AiToolRequest req, Map<String,AiToolPlugin> builtins,
                                ObjectMapper json, FeishuTool sender, boolean insertable) {
        var note = ctx.requireNote(req.getNoteId());
        String text = switch (source) {
            case "note" -> note.getContent();
            case "selection" -> req.getSelection();
            default -> {
                var result = builtins.get(source).run(ctx, req);
                if (result.getData() instanceof Map<?,?> data && data.get("text") instanceof String s) {
                    yield Boolean.TRUE.equals(data.get("insertable")) ? s : "";
                }
                try { yield json.writeValueAsString(result.getData()); }
                catch (JsonProcessingException e) { throw error("无法读取数据源"); }
            }
        };
        text = check(text);
        for (Step step : steps) {
            String arg = step.arg();
            if (step.op().equals("feishu"))
                return sender.previewOrSend(ctx.userId(), req, note.getTitle() + "\n\n" + text);
            text = transform(step.op(),arg,text,ctx,java.time.Duration.ofSeconds(ctx.appProperties()==null?120:ctx.appProperties().getAi().getReadTimeoutSeconds()));
        }
        return AiToolResult.text(text, "", insertable);
    }

    static String transform(String op,String arg,String text,AiToolContext ctx,java.time.Duration timeout) {
        check(text);
            var lines = text.lines();
            return check(switch (op) {
                case "trim" -> lines.map(String::strip).filter(s -> !s.isEmpty()).collect(Collectors.joining("\n"));
                case "unique" -> lines.distinct().collect(Collectors.joining("\n"));
                case "sort" -> lines.sorted().collect(Collectors.joining("\n"));
                case "reverse" -> {
                    var list = new ArrayList<>(lines.toList());
                    Collections.reverse(list);
                    yield String.join("\n", list);
                }
                case "take" -> lines.limit(Integer.parseInt(arg)).collect(Collectors.joining("\n"));
                case "keep" -> lines.filter(s -> s.contains(arg)).collect(Collectors.joining("\n"));
                case "drop" -> lines.filter(s -> !s.contains(arg)).collect(Collectors.joining("\n"));
                case "starts" -> lines.filter(s -> s.startsWith(arg)).collect(Collectors.joining("\n"));
                case "heading" -> arg + "\n" + text;
                case "prefix", "number" -> {
                    StringBuilder out = new StringBuilder();
                    int n = 0;
                    for (String line : lines.toList()) {
                        out.append(op.equals("prefix") ? arg : (++n + ".")).append(' ').append(line).append('\n');
                        if (out.length() > 100000) throw error("结果过长");
                    }
                    yield out.toString();
                }
                case "ai" -> {
                    var modelConfig = ctx.currentRuntime();
                    if (modelConfig == null) throw new BizException(ResultCode.AI_NOT_CONFIGURED);
                    yield ctx.openAiClient().chatOnce(modelConfig, List.of(new Message("system", arg), new Message("user", text)),timeout);
                }
                default -> throw error("未知步骤");
            });
    }

    private static String check(String s) {
        if (s == null || s.isBlank()) throw error("没有可处理的内容，请检查选区或筛选条件");
        if (s.length() > 100000) throw error("单步结果最多 100000 字符");
        return s;
    }

    private static BizException error(String s) { return new BizException(ResultCode.BIZ_LIMIT, s); }
}
