package org.example.mynote.plugin.ext;

import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import java.net.URI;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/auth")
public class PluginRedirect {
    private final PluginAccounts accounts;
    @GetMapping("/plugin-start/{id}")
    public ResponseEntity<Void> start(@PathVariable UUID id) {
        String browser=UUID.randomUUID().toString();
        String url=accounts.redirect(id,browser);
        return ResponseEntity.status(303).location(URI.create(url)).cacheControl(CacheControl.noStore())
                .header("Referrer-Policy","no-referrer")
                .header("Set-Cookie","__Host-plugin="+browser+"; Max-Age=180; Path=/; Secure; HttpOnly; SameSite=None").build();
    }
    @PostMapping(value="/plugin-return",consumes=MediaType.APPLICATION_FORM_URLENCODED_VALUE,produces="text/plain;charset=UTF-8")
    public String callback(@RequestParam UUID state,@RequestParam String code,@CookieValue("__Host-plugin") String browser,@RequestHeader("Origin") String origin) {
        accounts.callback(state,browser,code,origin);
        return "授权完成，请返回发起操作的栖迟插件页面。";
    }
}
