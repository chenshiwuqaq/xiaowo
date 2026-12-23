package org.example.mynote.plugin.builtin;

import org.example.mynote.plugin.*;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.regex.Pattern;

@Configuration
public class MarkdownTools {
    @Bean
    public AiToolPlugin outlineTool() {
        return new Extractor("outline", "提取大纲", "按层级列出 Markdown 标题，忽略围栏代码块。",
                Pattern.compile("^ {0,3}(#{1,6})\\s+(.+)$"));
    }

    @Bean
    public AiToolPlugin tasksTool() {
        return new Extractor("tasks", "汇总待办", "提取未勾选的 Markdown 任务，保留原文顺序。",
                Pattern.compile("^\\s*(?:[-+*]|\\d+[.)])\\s+\\[ ]\\s+(.+)$"));
    }

    record Extractor(String id, String name, String description, Pattern pattern) implements AiToolPlugin {
        public boolean agentCallable() { return true; }
        public boolean requiresModel() { return false; }
        public boolean insertable() { return true; }
        public String renderType() { return "text"; }

        public AiToolResult run(AiToolContext ctx, AiToolRequest request) {
            var note = ctx.requireNote(request.getNoteId());
            String input = request.getSelection();
            if (input == null || input.isBlank()) input = note.getContent();
            StringBuilder output = new StringBuilder();
            String fence = null;
            for (String line : (input == null ? "" : input).lines().toList()) {
                String trimmed = line.strip();
                if (fence != null) {
                    if (trimmed.startsWith(fence) && trimmed.chars().distinct().count() == 1) fence = null;
                    continue;
                }
                if (trimmed.startsWith("~~~") || trimmed.startsWith("```")) {
                    int length = 3;
                    while (length < trimmed.length() && trimmed.charAt(length) == trimmed.charAt(0)) length++;
                    fence = trimmed.substring(0, length);
                    continue;
                }
                var match = pattern.matcher(line);
                if (!match.matches()) continue;
                if (match.groupCount() == 2) {
                    output.append("  ".repeat(match.group(1).length() - 1)).append("- ").append(match.group(2));
                } else {
                    output.append("- [ ] ").append(match.group(1));
                }
                output.append('\n');
            }
            return output.isEmpty() ? AiToolResult.text("没有匹配的条目", "", false)
                    : AiToolResult.text(output.toString(), "", true);
        }
    }
}
