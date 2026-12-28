package org.example.mynote.controller;

import jakarta.persistence.*;
import lombok.RequiredArgsConstructor;
import org.example.mynote.common.*;
import org.example.mynote.config.AppProperties;
import org.example.mynote.service.*;
import org.springframework.http.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.Serializable;
import java.nio.file.*;
import java.security.*;
import java.util.*;

@RestController
@RequestMapping("/api/sync/v1/assets")
@RequiredArgsConstructor
public class SyncAssetController {
    private final EntityManager em;
    private final SyncJournal journal;
    private final AppProperties settings;
    private final FileService files;

    @Embeddable
    @lombok.NoArgsConstructor @lombok.AllArgsConstructor @lombok.EqualsAndHashCode
    public static class Key implements Serializable {
        public long userId;
        public String assetUid;
    }
    @Entity(name="SyncAsset") @Table(name="mn_sync_asset")
    public static class Asset {
        @EmbeddedId public Key key;
        public String url, sha256;
        public long byteCount;
    }

    public record Info(String assetUid, String url, long size, String sha256) {}
    private Info info(Asset a) { return new Info(a.key.assetUid,a.url,a.byteCount,a.sha256); }

    private static String digest(byte[] data) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data)); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private static boolean image(String name, byte[] data) {
        String lower=Objects.toString(name,"").toLowerCase(Locale.ROOT);
        if (data.length<12) return false;
        String prefix=HexFormat.of().formatHex(data,0,12);
        return (lower.endsWith(".png") && prefix.startsWith("89504e470d0a1a0a"))
                || ((lower.endsWith(".jpg") || lower.endsWith(".jpeg")) && prefix.startsWith("ffd8ff"))
                || (lower.endsWith(".gif") && prefix.startsWith("47494638"))
                || (lower.endsWith(".webp") && prefix.startsWith("52494646") && prefix.endsWith("57454250"));
    }

    @PostMapping
    @Transactional(rollbackFor=Exception.class)
    public Result<Info> upload(@RequestParam("assetUid") UUID id, @RequestParam("file") MultipartFile file) throws IOException {
        long user=UserContext.require();
        if (!journal.lock(user).strictMode) throw new BizException("未开放同步写入");
        if (file.getSize()>16*1024*1024) throw new BizException("图片过大");
        byte[] bytes=file.getBytes();
        if (!image(file.getOriginalFilename(),bytes)) throw new BizException("不支持的图片格式");
        var key=new Key(user,id.toString());
        String sha=digest(bytes);
        Asset previous=em.find(Asset.class,key);
        if (previous!=null) {
            if (!sha.equals(previous.sha256)) throw new BizException("资源标识已占用");
            return Result.ok(info(previous));
        }
        var asset=new Asset();
        asset.key=key;
        asset.url=files.upload(file,"image").getUrl();
        asset.sha256=sha;
        asset.byteCount=bytes.length;
        em.persist(asset);
        return Result.ok(info(asset));
    }

    @GetMapping
    @Transactional(readOnly=true)
    public Result<List<Info>> list(@RequestParam(value="after",defaultValue="") String after) {
        var items=em.createQuery("select a from SyncAsset a where a.key.userId=:u and a.key.assetUid>:after order by a.key.assetUid",Asset.class)
                .setParameter("u",UserContext.require()).setParameter("after",after).setMaxResults(100).getResultList();
        return Result.ok(items.stream().map(this::info).toList());
    }

    @GetMapping("/{uid}")
    public ResponseEntity<byte[]> download(@PathVariable("uid") UUID uid) throws IOException {
        Asset a=em.find(Asset.class,new Key(UserContext.require(),uid.toString()));
        if (a==null) throw new BizException(ResultCode.NOT_FOUND);
        var upload=settings.getUpload();
        var root=Path.of(upload.getDir()).toRealPath();
        if (!a.url.startsWith(upload.getUrlPrefix()+"/image/")) throw new BizException(ResultCode.NOT_FOUND);
        var file=root.resolve(a.url.substring(upload.getUrlPrefix().length()+1)).toRealPath();
        if (!file.startsWith(root) || Files.size(file)!=a.byteCount) throw new BizException(ResultCode.NOT_FOUND);
        byte[] bytes=Files.readAllBytes(file);
        if (!a.sha256.equals(digest(bytes))) throw new BizException("资源摘要不匹配");
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header("X-Content-Type-Options","nosniff").eTag(a.sha256).body(bytes);
    }
}
