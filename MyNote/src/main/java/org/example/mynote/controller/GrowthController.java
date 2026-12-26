package org.example.mynote.controller;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.example.mynote.common.Result;
import org.example.mynote.service.GrowthService;
import org.example.mynote.vo.GrowthVO;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/user/growth")
@RequiredArgsConstructor
public class GrowthController {
    private final GrowthService growth;

    @GetMapping
    public Result<GrowthVO> current() {
        return Result.ok(growth.current());
    }

    @PostMapping("/check-in")
    public Result<GrowthVO> checkIn() {
        return Result.ok(growth.checkIn());
    }

    public record TitleRequest(@NotNull Integer rank, String title) {}

    @PutMapping("/title")
    public Result<GrowthVO> equip(@Valid @RequestBody TitleRequest request) {
        return Result.ok(growth.equip(request.rank(), request.title()));
    }
}
