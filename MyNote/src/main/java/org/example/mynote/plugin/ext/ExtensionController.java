package org.example.mynote.plugin.ext;

import lombok.RequiredArgsConstructor;
import org.example.mynote.common.Result;
import org.example.mynote.common.UserContext;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.util.*;

@RestController
@RequestMapping("/api/extensions")
@RequiredArgsConstructor
public class ExtensionController {
    private final ExtensionStore store;
    private final Packages packages;
    private final ExtensionRuntime runtime;
    private final PlatformStorage storage;
    private final PlatformAccess access;
    public record Personal(String name,String endpoint) {}
    public record Binding(Long connectionId) {}
    public record Enabled(boolean enabled) {}
    public record Sample(String tool, com.fasterxml.jackson.databind.JsonNode args) {}

    @PostMapping("/{id}/simulate")
    public Result<Object> simulate(@PathVariable long id,@RequestBody Sample sample) {
        return Result.ok(runtime.simulate(UserContext.require(),id,sample.tool(),sample.args()).getData());
    }

    @GetMapping("/connections")
    public Result<List<ExtensionStore.Connection>> connections() {
        return Result.ok(store.connections(UserContext.require()));
    }

    @PostMapping("/connections")
    public Result<Void> connect(@RequestBody Personal request) {
        long user=UserContext.require();
        packages.discover(request.endpoint());
        store.addConnection(user,request.name(),request.endpoint());
        return Result.ok();
    }

    @DeleteMapping("/connections/{id}")
    public Result<Void> revoke(@PathVariable long id) {
        store.revoke(UserContext.require(),id);
        return Result.ok();
    }

    @PutMapping("/{id}/enabled")
    public Result<Void> enable(@PathVariable long id,@RequestBody Enabled request) {
        store.enable(UserContext.require(),id,request.enabled());
        return Result.ok();
    }

    @PutMapping("/{id}/binding")
    public Result<Void> bind(@PathVariable long id,@RequestBody Binding request) {
        long user=UserContext.require();
        var m=store.download(user,id).manifest();
        if (!"mcp".equals(m.runtime())) throw ExtensionStore.missing();
        if (request.connectionId()!=null) {
            var c=store.connections(user).stream().filter(x->request.connectionId().equals(x.id())).findFirst().orElseThrow(ExtensionStore::missing);
            Packages.verify(m,packages.discover(c.endpoint()));
        }
        store.bind(user,id,request.connectionId());
        return Result.ok();
    }
    public record Endpoint(String endpoint) {}
    public record Publication(boolean published) {}
    public record Grants(Set<String> permissions,String digest) {}
    public record Content(String content) {}

    @GetMapping
    public Result<List<ExtensionStore.Listing>> catalog() {
        return Result.ok(store.catalog(UserContext.require()));
    }

    @GetMapping("/windows")
    public Result<List<ExtensionStore.Listing>> windows(jakarta.servlet.http.HttpServletResponse response) {
        response.setHeader("Cache-Control","private, no-store");
        long user=UserContext.require();
        if(!store.pilot(user))return Result.ok(List.of());
        var open=storage.windows(user);
        if(open.isEmpty())return Result.ok(List.of());
        return Result.ok(store.catalog(user).stream().filter(r->open.contains(r.pluginId()) && r.installed()
                && r.enabled() && r.manifest().v2() && store.available(user,r.manifest())
                && r.manifest().platform().entries().stream().anyMatch(e->"library".equals(e.surface()))).toList());
    }

    public record Window(boolean open) {}
    @PutMapping("/{id}/window")
    @org.springframework.transaction.annotation.Transactional
    public Result<Void> window(@PathVariable long id,@RequestBody Window request) {
        long user=UserContext.require();
        var host=access.host(id,null,true);
        V2Package.require(host.plan().entries().stream().anyMatch(e->"library".equals(e.surface())),"该插件没有独立页面");
        if(request.open())storage.put(user,host.pid(),PlatformStorage.WINDOW,true);
        else storage.remove(user,host.pid(),PlatformStorage.WINDOW);
        return Result.ok();
    }

    @PostMapping("/inspect")
    public Result<Manifest> inspect(@RequestParam("file") MultipartFile file) {
        return Result.ok(packages.inspect(UserContext.require(),file));
    }

    @PostMapping("/upload")
    public Result<Void> upload(@RequestParam("file") MultipartFile file) {
        packages.upload(UserContext.require(),file);
        return Result.ok();
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<byte[]> download(@PathVariable long id) {
        return ResponseEntity.ok().header("Content-Disposition","attachment; filename=plugin-"+id+".zip")
                .header("Content-Type","application/zip").body(packages.download(UserContext.require(),id));
    }

    @PostMapping("/discover")
    public Result<List<Manifest.Tool>> discover(@RequestBody Endpoint request) {
        UserContext.require();
        return Result.ok(packages.discover(request.endpoint()));
    }

    @PostMapping("/mcp")
    public Result<Void> register(@RequestBody Manifest manifest) {
        packages.register(UserContext.require(),manifest);
        return Result.ok();
    }

    @PutMapping("/{id}/publish")
    public Result<Void> publish(@PathVariable long id, @RequestBody Publication request) {
        store.publish(UserContext.require(),id,request.published());
        return Result.ok();
    }

    @PutMapping("/{id}/install")
    public Result<Void> install(@PathVariable long id, @RequestBody Grants request) {
        store.install(UserContext.require(),id,request.permissions(),request.digest());
        return Result.ok();
    }

    @DeleteMapping("/{id}/install")
    public Result<Void> uninstall(@PathVariable long id) {
        store.uninstall(UserContext.require(),id);
        return Result.ok();
    }

    @PostMapping("/{id}/like")
    public Result<ExtensionStore.LikeState> like(@PathVariable long id) {
        return Result.ok(store.like(UserContext.require(), id));
    }

    @GetMapping("/{id}/comments")
    public Result<List<ExtensionStore.Comment>> comments(@PathVariable long id) {
        return Result.ok(store.comments(UserContext.require(), id));
    }

    @PostMapping("/{id}/comments")
    public Result<ExtensionStore.Comment> comment(@PathVariable long id, @RequestBody Content request) {
        return Result.ok(store.comment(UserContext.require(), id, request == null ? "" : request.content()));
    }

    @DeleteMapping("/comments/{commentId}")
    public Result<Void> deleteComment(@PathVariable long commentId) {
        store.deleteComment(UserContext.require(), commentId);
        return Result.ok();
    }

    @DeleteMapping("/{id}")
    public Result<Void> remove(@PathVariable long id) {
        store.remove(UserContext.require(), id);
        return Result.ok();
    }

    @GetMapping("/logs")
    public Result<List<ExtensionStore.Log>> logs() {
        return Result.ok(store.logs(UserContext.require()));
    }
}
