package org.example.mynote.service;

import jakarta.validation.constraints.*;
import lombok.RequiredArgsConstructor;
import org.example.mynote.common.BizException;
import org.example.mynote.common.ResultCode;
import org.example.mynote.common.UserContext;
import org.example.mynote.dao.UserDAO;
import org.example.mynote.vo.NoteTypes;
import org.example.mynote.vo.NoteTypes.Entry;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class NoteTypeService {
    private final UserDAO users;
    private final SyncJournal journal;
    private final AccountPreferences account;

    public NoteTypes forUser(long userId) {
        var user = users.findById(userId).orElseThrow(() -> new BizException(ResultCode.NOT_FOUND));
        return account.noteTypes(user.getAiFeatureMap());
    }

    public record Edit(@NotBlank @Size(max = 16, message = "名称最多 16 个字") String name,
                       @NotNull @Pattern(regexp = "research|life|creation|general") String mode,
                       @NotNull List<@NotBlank @Size(max = 160) String> plugins, boolean makeDefault) {}

    /** 只更新单个类型。同一账户的并发创建、改名、签到、偏好更新串行合并。 */
    @Transactional
    public NoteTypes save(Integer id, Edit edit, Set<String> available) {
        var user = users.findLockedById(UserContext.require())
                .orElseThrow(() -> new BizException(ResultCode.NOT_FOUND));
        var catalog = account.noteTypes(user.getAiFeatureMap());
        var items = new ArrayList<>(catalog.items());
        String name = edit.name().strip();
        if (name.isBlank() || name.length() > 16 || name.codePoints().anyMatch(Character::isISOControl)) {
            throw new BizException("请输入 1 到 16 个字的类型名称");
        }
        for (var item : items) {
            if (!Integer.valueOf(item.id()).equals(id) && item.name().equalsIgnoreCase(name)) {
                throw new BizException("已有同名笔记类型");
            }
        }
        // mn_note.note_type 为 TINYINT UNSIGNED。
        int number = id == null ? items.stream().mapToInt(Entry::id).max().orElse(0) + 1 : id;
        if (number > 255) throw new BizException("笔记类型数量已达上限");
        var old = id == null ? null : catalog.require(id);
        var plugins = edit.plugins().stream().distinct().toList();
        for (String plugin : plugins) {
            if (!available.contains(plugin) && (old == null || !old.plugins().contains(plugin))) {
                throw new BizException("插件列表已变化，请刷新后重试");
            }
        }
        var entry = new Entry(number, name, edit.mode(), plugins, false);
        if (old == null) items.add(entry);
        else items.set(items.indexOf(old), entry);
        var result = new NoteTypes(edit.makeDefault() ? number : catalog.defaultId(), items);
        account.saveNoteTypes(user, result);
        journal.catalog(user.getId());
        return result;
    }
}
