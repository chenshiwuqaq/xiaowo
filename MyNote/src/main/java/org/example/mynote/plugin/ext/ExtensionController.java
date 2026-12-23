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
    public record Endpoint(String endpoint) {}
    public record Publication(boolean published) {}
    public record Grants(Set<String> permissions) {}

    @GetMapping
    public Result<List<ExtensionStore.Listing>> catalog() {
        return Result.ok(store.catalog(UserContext.require()));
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
        store.install(UserContext.require(),id,request.permissions());
        return Result.ok();
    }

    @DeleteMapping("/{id}/install")
    public Result<Void> uninstall(@PathVariable long id) {
        store.uninstall(UserContext.require(),id);
        return Result.ok();
    }

    @GetMapping("/logs")
    public Result<List<ExtensionStore.Log>> logs() {
        return Result.ok(store.logs(UserContext.require()));
    }
}
