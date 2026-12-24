package team.upao.dev.vouchers.enums;

import java.math.BigDecimal;
import java.time.LocalDate;

/** Tasas que incluyen el Impuesto de Promoción Municipal. */
public enum IgvPlan {
    GENERAL,
    /** Leyes 32219 y 32387: 8% + 2.5% en 2026 y 12% + 3% en 2027. Después rige la tasa general. */
    RESTAURANTE_MYPE,
    /** Sin IGV: el negocio debe tener derecho a ello (por ejemplo, la exoneración de la Amazonía). */
    EXONERADO,
    /** Sin IGV, como operación fuera del impuesto. */
    INAFECTO;

    public static final BigDecimal GENERAL_RATE = new BigDecimal("18.00");

    public BigDecimal rateOn(LocalDate date) {
        if (this == GENERAL) return GENERAL_RATE;
        if (!isTaxed()) return BigDecimal.ZERO.setScale(2);
        return switch (date.getYear()) {
            case 2026 -> new BigDecimal("10.50");
            case 2027 -> new BigDecimal("15.00");
            default -> GENERAL_RATE;
        };
    }

    public boolean isTaxed() {
        return this != EXONERADO && this != INAFECTO;
    }

    /** Código tipo_de_igv de Nubefact para una venta normal. */
    public int nubefactCode() {
        return switch (this) {
            case EXONERADO -> 8;
            case INAFECTO -> 9;
            default -> 1;
        };
    }
}
