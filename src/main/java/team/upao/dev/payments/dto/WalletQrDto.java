package team.upao.dev.payments.dto;

import jakarta.validation.constraints.NotBlank;

/** @param image imagen como data URL, o null si todavía no se cargó */
public record WalletQrDto(@NotBlank(message = "La imagen del QR es obligatoria") String image) {}
