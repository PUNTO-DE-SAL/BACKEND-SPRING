package team.upao.dev.vouchers.enums;

public enum VoucherStatus {
    /** Número reservado; no se sabe si Nubefact lo recibió. */
    PENDING,
    /** En Nubefact, a la espera de la respuesta de SUNAT. */
    SENT,
    ACCEPTED,
    /** SUNAT o Nubefact no lo admitió: se puede emitir otro por el mismo pago. */
    REJECTED,
    /** Anulación pedida, a la espera de SUNAT. */
    VOIDING,
    VOIDED
}
