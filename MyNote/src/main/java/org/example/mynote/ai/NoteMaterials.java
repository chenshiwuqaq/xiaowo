package org.example.mynote.ai;

import org.example.mynote.common.BizException;
import org.example.mynote.common.ResultCode;
import org.example.mynote.dao.NoteDAO;
import org.example.mynote.dto.AiNotesDTO.Source;
import org.example.mynote.entity.NoteDO;
import org.example.mynote.util.WordCountUtil;

import java.util.*;
import java.util.stream.Collectors;

/** 只读的有序笔记集合。云端只认当前账号、版本匹配的原文，本机稿只使用显式提交的文本。 */
public record NoteMaterials(List<Source> notes) {
    /** 插件结果用首篇云端笔记作归档键，本机稿独立使用 0，具体范围由运行指纹隔离。 */
    public static Long anchor(List<Source> sources) {
        return Objects.requireNonNullElse(sources.get(0).id(), 0L);
    }

    public NoteDO asNote(long user) {
        NoteDO view = new NoteDO();
        view.setUserId(user);
        view.setId(anchor(notes));
        view.setTitle(titles());
        view.setContent(render(96000, false));
        return view;
    }

    public static NoteMaterials resolve(NoteDAO dao, long user, List<Source> sources) {
        if (sources == null || sources.isEmpty() || sources.size() > 50) throw new BizException("请选择 1 到 50 篇笔记");
        var ids = sources.stream().map(Source::id).filter(Objects::nonNull).toList();
        if (!ids.isEmpty() && (ids.size() != sources.size() || ids.stream().distinct().count() != ids.size()))
            throw new BizException("笔记选择无效，请重新选择");
        Map<Long, NoteDO> owned = new HashMap<>();
        if (!ids.isEmpty()) {
            for (var n : dao.findByIdInAndUserIdAndDeletedFalse(ids, user)) owned.put(n.getId(), n);
            if (owned.size() != ids.size()) throw new BizException(ResultCode.NOT_FOUND, "所选笔记不可用，请重新选择");
        }
        List<Source> ordered = new ArrayList<>();
        for (var s : sources) {
            if (s.id() != null) {
                var n = owned.get(s.id());
                if (!n.getRevision().equals(s.revision()))
                    throw new BizException(ResultCode.VERSION_CONFLICT, "笔记已变化，请刷新后重新选择");
                s = new Source(n.getId(), n.getRevision(), n.getTitle(), n.getContent());
            }
            if (s.content() == null || s.content().isBlank())
                throw new BizException("第 " + (ordered.size() + 1) + " 篇笔记没有正文，请移除后重试");
            ordered.add(new Source(s.id(), s.revision(), s.title() == null || s.title().isBlank() ? "无标题笔记" : s.title(), s.content()));
        }
        return new NoteMaterials(List.copyOf(ordered));
    }

    public String titles() {
        return notes.stream().map(Source::title).collect(Collectors.joining("、"));
    }

    /** 短篇优先完整保留，剩余字符由长篇均分，每篇保留标题、开头和结尾。 */
    public String render(int limit, boolean plain) {
        int count = notes.size();
        if (limit < count * 36) {
            String full = render(count * 36, plain);
            if (full.length() <= limit && !full.contains("…[省略]…")) return full;
            throw new BizException("插件参数长度不足以容纳全部笔记，请减少篇数");
        }
        String[] headings = new String[count], bodies = new String[count];
        int[] sizes = new int[count];
        int remaining = limit - 2 * (count - 1);
        for (int i = 0; i < count; i++) {
            var n = notes.get(i);
            headings[i] = "[" + (i + 1) + "]《" + excerpt(n.title().replaceAll("[\\r\\n]+", " "), limit / count / 3) + "》\n";
            remaining -= headings[i].length();
            bodies[i] = plain ? WordCountUtil.stripMarkdown(n.content()) : n.content();
        }
        var byLength = java.util.stream.IntStream.range(0,count).boxed()
                .sorted(Comparator.comparingInt(i -> bodies[i].length())).toList();
        int left = count;
        for (int i : byLength) {
            sizes[i] = Math.min(bodies[i].length(), remaining / left--);
            remaining -= sizes[i];
        }
        var text = new StringJoiner("\n\n");
        for (int i = 0; i < count; i++) text.add(headings[i] + excerpt(bodies[i], sizes[i]));
        return text.toString();
    }

    private static String excerpt(String text, int limit) {
        if (text.length() <= limit) return text;
        String marker = "…[省略]…";
        int head = (limit - marker.length()) * 3 / 5;
        int tail = text.length() - (limit - marker.length() - head);
        if (head > 0 && Character.isHighSurrogate(text.charAt(head - 1))) head--;
        if (tail < text.length() && Character.isLowSurrogate(text.charAt(tail))) tail++;
        return text.substring(0, head) + marker + text.substring(tail);
    }
}
