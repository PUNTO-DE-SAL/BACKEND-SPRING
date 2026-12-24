package team.upao.dev.common.utils;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/** Fechas del restaurante, sin depender de la zona horaria del servidor. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public class BusinessTime {
    public static final ZoneId ZONE = ZoneId.of("America/Lima");

    public static LocalDate today() {
        return LocalDate.now(ZONE);
    }

    /** Inicio de un filtro por fechas; sin fecha no limita. */
    public static Instant filterStart(LocalDate from) {
        return startOfDay(from != null ? from : LocalDate.of(2000, 1, 1));
    }

    /** Fin (excluido) de un filtro por fechas que incluye todo el día {@code to}; sin fecha no limita. */
    public static Instant filterEnd(LocalDate to) {
        return startOfDay(to != null ? to.plusDays(1) : LocalDate.of(2100, 1, 1));
    }

    public static Instant startOfDay(LocalDate date) {
        return date.atStartOfDay(ZONE).toInstant();
    }
}
