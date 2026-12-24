package team.upao.dev.vouchers.dto;

import team.upao.dev.vouchers.enums.VoucherStatus;

import java.time.LocalDate;

/**
 * Filtros de la lista de comprobantes; se combinan y los que faltan no se aplican.
 *
 * @param q    número (B001-000006, B001-6 o 6), serie, o nombre o documento del cliente
 * @param from primer día incluido
 * @param to   último día incluido
 */
public record VoucherFilterDto(String q, VoucherStatus status, LocalDate from, LocalDate to) {
}
