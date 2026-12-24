package team.upao.dev.vouchers.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record VoidVoucherDto(@NotBlank @Size(min = 3, max = 100) String reason) {}
