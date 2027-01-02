package org.example.mynote.service;

import jakarta.annotation.PreDestroy;
import jakarta.mail.*;
import jakarta.mail.internet.InternetAddress;
import org.example.mynote.common.BizException;
import org.example.mynote.common.ResultCode;
import org.example.mynote.common.UserContext;
import org.jsoup.Jsoup;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

@Service
@EnableScheduling
public class QqMailbox {
    private static final int PAGE = 20;
    private static final long TTL = 600_000;
    private final Semaphore slots = new Semaphore(8);
    private final Map<UUID, Inbox> active = new ConcurrentHashMap<>();
    private final Map<Long, Long> lastAttempt = new ConcurrentHashMap<>();

    public record Header(long uid, String subject, String from, Long date, boolean unread) {}
    public record Page(UUID session, int total, List<Header> messages) {}
    private record Inbox(long user, Store store, Folder folder, long expires) {}

    static Store newStore() throws MessagingException {
        Properties options = new Properties();
        options.setProperty("mail.imaps.ssl.checkserveridentity", "true");
        options.setProperty("mail.imaps.connectiontimeout", "7000");
        options.setProperty("mail.imaps.timeout", "12000");
        options.setProperty("mail.imaps.writetimeout", "7000");
        options.setProperty("mail.imaps.peek", "true");
        options.setProperty("mail.imaps.fetchsize", "65536");
        return Session.getInstance(options).getStore("imaps");
    }

    public Page connect(String address, String code) {
        long user = UserContext.require();
        if (address == null || !address.matches("(?i)[a-z0-9._+-]{1,64}@qq\\.com")
                || code == null || !code.matches("[a-zA-Z0-9]{16}")) {
            throw new BizException("请填写完整的 QQ 邮箱地址和 16 位授权码");
        }
        long now = System.currentTimeMillis();
        synchronized (lastAttempt) {
            if (now - lastAttempt.getOrDefault(user, 0L) < 10_000)
                throw new BizException("登录过于频繁，请稍等 10 秒");
            lastAttempt.put(user, now);
        }
        if (!slots.tryAcquire()) throw new BizException("邮箱连接已满，请稍后重试");
        Store store = null;
        boolean retained = false;
        try {
            store = newStore();
            store.connect("imap.qq.com", 993, address, code);
            Folder folder = store.getFolder("INBOX");
            folder.open(Folder.READ_ONLY);
            UUID id = UUID.randomUUID();
            Page page = list(id, folder, 1);
            active.put(id, new Inbox(user, store, folder, now + TTL));
            retained = true; // 后续请求仅使用随机会话标识
            return page;
        } catch (AuthenticationFailedException e) {
            throw new BizException(ResultCode.LOGIN_FAILED,"QQ 邮箱拒绝登录，请检查邮箱地址、IMAP 服务和授权码");
        } catch (Exception e) {
            throw new BizException("连接 QQ 邮箱失败，请稍后重试");
        } finally {
            if (!retained) release(store);
        }
    }

    private static Page list(UUID id, Folder folder, int page) throws MessagingException {
        int count = folder.getMessageCount();
        int end = count - (page - 1) * PAGE;
        if (end <= 0) return new Page(id, count, List.of());
        Message[] items = folder.getMessages(Math.max(1, end - PAGE + 1), end);
        FetchProfile fetch = new FetchProfile();
        fetch.add(FetchProfile.Item.ENVELOPE);
        fetch.add(FetchProfile.Item.FLAGS);
        fetch.add(UIDFolder.FetchProfileItem.UID);
        folder.fetch(items, fetch);
        List<Header> headers = new ArrayList<>();
        for (int i = items.length - 1; i >= 0; i--) {
            Message m = items[i];
            if (m.isExpunged()) continue;
            Address[] senders = m.getFrom();
            String from = senders == null || senders.length == 0 ? "未知发件人"
                    : senders[0] instanceof InternetAddress a ? a.toUnicodeString() : senders[0].toString();
            Date sent = m.getSentDate();
            headers.add(new Header(((UIDFolder) folder).getUID(m),
                    Objects.toString(m.getSubject(), "无主题"), from,
                    sent == null ? null : sent.getTime(), !m.isSet(Flags.Flag.SEEN)));
        }
        return new Page(id, count, headers);
    }

    public Page page(UUID id, int page) {
        if (page < 1 || page > 100000) throw new BizException("页码无效");
        return read(id, folder -> list(id, folder, page));
    }

    public String message(UUID id, long uid) {
        if (uid <= 0 || uid > 0xffffffffL) throw new BizException("邮件编号无效");
        return read(id, folder -> {
            Message message = ((UIDFolder) folder).getMessageByUID(uid);
            if (message == null || message.isExpunged()) throw new BizException("邮件已移走，请刷新收件箱");
            String body = text(message, 0);
            if (body.isBlank()) throw new BizException("这封邮件没有可读取的文字正文");
            return body;
        });
    }

    // 仅提取一份正文，不解析附件、转发的邮件或远程资源。
    static String text(Part part, int depth) throws MessagingException, IOException {
        if (depth > 6 || Part.ATTACHMENT.equalsIgnoreCase(part.getDisposition()) || part.getFileName() != null)
            return "";
        if (part.isMimeType("multipart/*")) {
            Multipart parts = (Multipart) part.getContent();
            for (int i = 0; i < Math.min(32, parts.getCount()); i++) {
                var child = parts.getBodyPart(i);
                if (child.isMimeType("text/plain")) {
                    String plain = text(child, depth + 1);
                    if (!plain.isBlank()) return plain;
                }
            }
            for (int i = 0; i < Math.min(32, parts.getCount()); i++) {
                if (parts.getBodyPart(i).isMimeType("text/plain")) continue;
                String body = text(parts.getBodyPart(i), depth + 1);
                if (!body.isBlank()) return body;
            }
            return "";
        }
        boolean html = part.isMimeType("text/html");
        if (!html && !part.isMimeType("text/plain")) return "";
        if (part.getSize() < 0 || part.getSize() > 512 * 1024)
            throw new BizException("正文过大，请在 QQ 邮箱中阅读");
        String body = (String) part.getContent();
        if (html) {
            var doc = Jsoup.parse(body);
            doc.select("script,style,noscript,iframe,object,svg").remove();
            body = doc.body().wholeText();
        }
        return body.replace("\0", "").strip();
    }

    private interface Reader<T> { T apply(Folder folder) throws MessagingException, IOException; }

    private <T> T read(UUID id, Reader<T> reader) {
        long user = UserContext.require();
        Inbox box = id == null ? null : active.get(id);
        if (box == null || box.user != user) throw expired();
        synchronized (box) {
            if (active.get(id) != box || System.currentTimeMillis() >= box.expires) throw expired();
            try {
                if (!box.folder.isOpen()) throw new FolderClosedException(box.folder);
                return reader.apply(box.folder);
            } catch (FolderClosedException | StoreClosedException e) {
                close(id);
                throw expired();
            } catch (BizException e) {
                throw e;
            } catch (Exception e) {
                throw new BizException("读取失败，请刷新或在 QQ 邮箱中查看");
            }
        }
    }

    private BizException expired() {
        return new BizException(ResultCode.NOT_FOUND, "邮箱连接已失效，请重新登录邮箱");
    }

    public void close(UUID id) {
        long user = UserContext.require();
        Inbox box = id == null ? null : active.get(id);
        if (box != null && box.user == user) disconnect(id, box);
    }

    private void disconnect(UUID id, Inbox box) {
        synchronized (box) {
            if (active.remove(id, box)) release(box.store);
        }
    }

    private void release(Store store) {
        try { if (store != null) store.close(); } catch (MessagingException ignored) {}
        finally { slots.release(); }
    }

    @Scheduled(fixedDelay = 30000)
    public void sweep() {
        long now = System.currentTimeMillis();
        active.forEach((id, box) -> { if (now >= box.expires) disconnect(id, box); });
        lastAttempt.values().removeIf(t -> now - t > 10_000);
    }

    @PreDestroy
    public void shutdown() {
        active.forEach(this::disconnect);
    }
}
