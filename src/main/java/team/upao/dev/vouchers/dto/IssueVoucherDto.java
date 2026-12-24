package team.upao.dev.vouchers.dto;

import jakarta.validation.constraints.NotNull;
import team.upao.dev.vouchers.enums.VoucherType;

/** customerId reemplaza al cliente del pago; sin ninguno la boleta sale a clientes varios. */
public record IssueVoucherDto(@NotNull Long paymentId, @NotNull VoucherType type, Long customerId) {}
