package team.upao.dev.payments.enums;

public enum PaymentType {
    CASH,
    /** QR de Culqi: se confirma solo, con comisión */
    MOBILE_WALLET,
    /** Al QR propio del negocio: lo confirma el cajero, sin comisión de Culqi */
    YAPE,
    PLIN;

    public boolean hasOwnQr() {
        return this == YAPE || this == PLIN;
    }
}
