package org.example.mynote.controller;

import lombok.RequiredArgsConstructor;
import org.example.mynote.common.Result;
import org.example.mynote.service.NoteShares;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api")
public class NoteShareController {
    private final NoteShares shares;

    @GetMapping("/note/{id}/share")
    public ResponseEntity<Result<String>> status(@PathVariable("id") long id) throws IOException {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Result.ok(shares.link(id, false)));
    }

    @PostMapping("/note/{id}/share")
    public Result<String> enable(@PathVariable("id") long id) throws IOException {
        return Result.ok(shares.link(id, true));
    }

    @DeleteMapping("/note/{id}/share")
    public Result<Void> disable(@PathVariable("id") long id) {
        shares.revoke(id);
        return Result.ok();
    }

    public record Access(String key) {}

    // 令牌位于网页 URL 片段中，通过请求体提交，避免进入访问日志。
    @PostMapping("/shared-note")
    public ResponseEntity<Result<NoteShares.Article>> read(@RequestBody Access access) throws IOException {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Result.ok(shares.read(access.key())));
    }
}
