package org.example.mynote.service;

import org.example.mynote.common.BizException;
import org.example.mynote.common.ResultCode;
import org.example.mynote.common.UserContext;
import org.example.mynote.config.AppProperties;
import org.example.mynote.dao.NoteDAO;
import org.example.mynote.entity.NoteDO;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

/** 单机部署：仅将授权保存在上传目录之外，正文始终读取当前笔记。 */
@Service
public class NoteShares {
    public record Article(String title, String content) {}
    private final Path directory;
    private final NoteDAO notes;
    private final SecureRandom random = new SecureRandom();

    public NoteShares(AppProperties properties, NoteDAO notes) {
        this.notes = notes;
        Path upload = Path.of(properties.getUpload().getDir()).toAbsolutePath().normalize();
        directory = upload.resolveSibling(".note-shares");
        if (directory.startsWith(upload)) throw new IllegalStateException("分享授权不可置于公开目录");
    }

    private NoteDO owned(long id) {
        NoteDO note = notes.findLockedByIdAndUserId(id, UserContext.require());
        if (note == null || !Boolean.FALSE.equals(note.getDeleted())) throw new BizException(ResultCode.NOT_FOUND);
        return note;
    }

    private Path file(NoteDO note) {
        return directory.resolve(note.getId() + "-" + java.util.UUID.fromString(note.getNoteUid()));
    }

    public boolean enabled(NoteDO note) {
        return Boolean.FALSE.equals(note.getDeleted()) && Files.isRegularFile(file(note));
    }

    private String token(NoteDO note) throws IOException {
        try {
            String value = Files.readString(file(note));
            if (!value.matches("[a-f0-9]{64}")) throw new IOException("分享授权不完整");
            return value;
        } catch (NoSuchFileException e) {
            return "";
        }
    }

    @Transactional
    public String link(long id, boolean create) throws IOException {
        NoteDO note = owned(id);
        String value = token(note);
        if (value.isEmpty()) {
            if (!create) return "";
            byte[] bytes = new byte[32];
            random.nextBytes(bytes);
            value = HexFormat.of().formatHex(bytes);
            Files.createDirectories(directory);
            Files.writeString(file(note), value, CREATE_NEW);
        }
        return id + "." + value;
    }

    @Transactional
    public void revoke(long id) {
        forget(owned(id));
    }

    public void forget(NoteDO note) {
        try {
            Files.deleteIfExists(file(note));
        } catch (IOException e) {
            throw new BizException("无法关闭分享，请稍后重试");
        }
    }

    @Transactional(readOnly = true)
    public Article read(String key) throws IOException {
        if (key == null || !key.matches("[1-9][0-9]{0,17}[.][a-f0-9]{64}"))
            throw new BizException(ResultCode.NOT_FOUND);
        int dot = key.indexOf('.');
        NoteDO note = notes.findById(Long.parseLong(key.substring(0, dot)))
                .orElseThrow(() -> new BizException(ResultCode.NOT_FOUND));
        if (!Boolean.FALSE.equals(note.getDeleted()) ||
                !MessageDigest.isEqual(token(note).getBytes(US_ASCII), key.substring(dot + 1).getBytes(US_ASCII)))
            throw new BizException(ResultCode.NOT_FOUND);
        return new Article(note.getTitle(), note.getContent());
    }
}
