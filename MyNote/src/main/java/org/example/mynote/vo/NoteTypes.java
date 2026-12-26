package org.example.mynote.vo;

import org.example.mynote.common.BizException;
import java.util.List;

/** 编号在账户内稳定，类型改名无需逐篇更新笔记。 */
public record NoteTypes(int defaultId, List<Entry> items) {
    public record Entry(int id, String name, String mode, List<String> plugins, boolean allExtensions) {}

    public Entry require(int id) {
        return items.stream().filter(item -> item.id == id).findFirst()
                .orElseThrow(() -> new BizException("笔记类型不存在，请刷新后重试"));
    }

    public Entry resolve(Integer id) {
        return items.stream().filter(item -> Integer.valueOf(item.id).equals(id)).findFirst()
                .orElse(new Entry(0, "其他", "general", List.of(), false));
    }
}
