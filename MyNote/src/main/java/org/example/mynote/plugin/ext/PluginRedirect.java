package org.example.mynote.plugin.ext;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.example.mynote.common.BizException;
import org.springframework.web.util.WebUtils;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import java.net.URI;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/auth")
public class PluginRedirect {
    private final PluginAccounts accounts;
    private static String key(UUID state) {return "__Host-plugin-"+state;}
    private static String cookie(UUID state,String value,int seconds) {
        return ResponseCookie.from(key(state),value).maxAge(seconds).path("/").secure(true)
                .httpOnly(true).sameSite("None").build().toString();
    }

    @GetMapping("/plugin-start/{id}")
    public ResponseEntity<Void> start(@PathVariable UUID id) {
        String browser=UUID.randomUUID().toString();
        var launch=accounts.redirect(id,browser);
        var response=ResponseEntity.status(303).location(URI.create(launch.url())).cacheControl(CacheControl.noStore())
                .header("Referrer-Policy","no-referrer");
        // Desktop launches and web tabs may share the same system browser.
        if (launch.oauth()) response.header(HttpHeaders.SET_COOKIE,cookie(id,browser,180));
        return response.build();
    }

    @PostMapping(value="/plugin-return",consumes=MediaType.APPLICATION_FORM_URLENCODED_VALUE,produces="text/plain;charset=UTF-8")
    public ResponseEntity<String> callback(@RequestParam UUID state,@RequestParam(required=false) String code,
                                           @RequestParam(required=false) String error,@RequestHeader("Origin") String origin,
                                           HttpServletRequest request) {
        var browser=WebUtils.getCookie(request,key(state));
        if (browser==null || request.getQueryString()!=null || (code==null)==(error==null)) return invalid();
        try {
            // A provider denial terminates this pending request. Do not reflect provider text.
            accounts.callback(state,browser.getValue(),code,origin);
        } catch (BizException ex) {return invalid();}
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("Referrer-Policy","no-referrer")
                .header(HttpHeaders.SET_COOKIE,cookie(state,"",0))
                .body(code==null?"授权未完成，请返回栖迟重新尝试。":"授权完成，请返回发起操作的栖迟插件页面。");
    }
    private static ResponseEntity<String> invalid() {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).body("授权已失效，请返回栖迟重新发起。");
    }
}
