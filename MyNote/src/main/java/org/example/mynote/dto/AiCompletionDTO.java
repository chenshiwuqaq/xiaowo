package org.example.mynote.dto;

import jakarta.validation.constraints.*;

public record AiCompletionDTO(
        @NotNull @Positive Long noteId,
        @NotNull @Size(max = 255) String title,
        @NotNull @Min(1) @Max(255) Integer noteType,
        @NotBlank @Size(max = 1500) String before,
        @NotNull @Size(max = 300) String after,
        @Size(max = 120) String previous,
        @NotNull @PositiveOrZero Long version) {
}
