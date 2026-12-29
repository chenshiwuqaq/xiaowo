package org.example.mynote.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

@Getter @Setter
public class ResetPasswordDTO {
    @NotBlank @Size(max = 50)
    private String account;
    @NotBlank @Size(max = 64)
    private String answer;
    @NotBlank @Size(min = 6, max = 32)
    private String newPassword;
}
