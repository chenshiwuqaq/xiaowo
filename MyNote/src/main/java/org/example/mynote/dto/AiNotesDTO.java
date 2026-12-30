package org.example.mynote.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;

/** 网页按版本引用云端笔记，Windows 也可发送用户确认过的本机稿。 */
public record AiNotesDTO(
        @NotBlank @Pattern(regexp = "chat|polish") String action,
        @NotEmpty @Size(max = 50) List<@NotNull @Valid Source> sources,
        @NotNull @Size(max = 2000) String instruction,
        @NotNull @Size(max = 4) List<@NotNull @Valid Turn> history) {
    public record Source(@Positive Long id, @Positive Long revision,
                         @Size(max = 255) String title, @Size(max = 60000) String content) {}
    public record Turn(@NotBlank @Size(max = 2000) String question,
                       @NotBlank @Size(max = 16000) String answer) {}
}
