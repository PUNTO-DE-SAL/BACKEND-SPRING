package team.upao.dev.payments.dto;

import team.upao.dev.payments.enums.PaymentType;

import java.time.LocalDate;

/**
 * Filtros de la lista de pagos; se combinan y los que faltan no se aplican.
 *
 * @param withoutVoucher solo los pagados sin comprobante vigente
 * @param q              ID del pago, o nombre o documento del cliente
 * @param from           primer día incluido
 * @param to             último día incluido
 */
public record PaymentFilterDto(String status, PaymentType paymentType, Boolean withoutVoucher,
                               String q, String tableNumber, LocalDate from, LocalDate to) {
}
