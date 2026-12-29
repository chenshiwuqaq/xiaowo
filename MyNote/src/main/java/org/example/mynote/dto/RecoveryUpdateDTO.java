package org.example.mynote.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

@Getter @Setter
public class RecoveryUpdateDTO {
    @NotBlank @Size(max = 80)
    private String question;
    @NotBlank @Size(max = 64)
    private String answer;
    @NotBlank @Size(max = 32)
    private String currentPassword;
}
