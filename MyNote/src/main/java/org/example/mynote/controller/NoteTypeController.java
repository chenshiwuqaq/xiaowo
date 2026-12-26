package org.example.mynote.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.example.mynote.common.Result;
import org.example.mynote.common.UserContext;
import org.example.mynote.plugin.AiToolRegistry;
import org.example.mynote.service.NoteTypeService;
import org.example.mynote.vo.AiToolVO;
import org.example.mynote.vo.NoteTypes;
import org.springframework.web.bind.annotation.*;

import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/user/note-types")
@RequiredArgsConstructor
public class NoteTypeController {
    private final NoteTypeService types;
    private final AiToolRegistry registry;

    @PostMapping
    public Result<NoteTypes> create(@Valid @RequestBody NoteTypeService.Edit edit) {
        return save(null, edit);
    }

    @PutMapping("/{id}")
    public Result<NoteTypes> update(@PathVariable Integer id, @Valid @RequestBody NoteTypeService.Edit edit) {
        return save(id, edit);
    }

    private Result<NoteTypes> save(Integer id, NoteTypeService.Edit edit) {
        var available = registry.listActive(UserContext.require()).stream()
                .map(AiToolVO::getId).collect(Collectors.toSet());
        return Result.ok(types.save(id, edit, available));
    }
}
