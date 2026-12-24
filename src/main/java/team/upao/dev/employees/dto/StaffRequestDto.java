package team.upao.dev.employees.dto;

import jakarta.validation.constraints.*;
import team.upao.dev.users.enums.UserRole;

/** Cuenta de una persona del equipo. Al editar, una contraseña vacía conserva la actual. */
public record StaffRequestDto(
        @NotBlank(message = "El nombre es obligatorio") @Size(max = 100) String name,
        @NotBlank(message = "El apellido es obligatorio") @Size(max = 100) String lastname,
        @NotNull(message = "El teléfono es obligatorio")
        @Pattern(regexp = "\\+51\\d{9}", message = "El teléfono debe tener 9 dígitos") String phone,
        @NotNull(message = "El usuario es obligatorio")
        @Pattern(regexp = "[A-Za-z0-9._-]{4,30}", message = "El usuario debe tener de 4 a 30 letras, números, puntos o guiones")
        String username,
        @NotBlank(message = "El correo es obligatorio") @Email(message = "El correo no es válido") @Size(max = 150) String email,
        @NotNull(message = "El puesto es obligatorio") UserRole role,
        @NotNull(message = "Indica si la cuenta está activa") Boolean active,
        String password) {}
