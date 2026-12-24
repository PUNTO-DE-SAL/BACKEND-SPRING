package team.upao.dev.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;
import team.upao.dev.common.decorators.ValidPassword;

@Getter @Setter
public class LoginDto {
    @NotBlank(message = "Username is required")
    @Size(max = 100)
    private String username;

    @NotBlank(message = "Password is required")
    @ValidPassword
    private String password;
}
