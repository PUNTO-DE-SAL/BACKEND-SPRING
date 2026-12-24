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

    public static Instant startOfDay(LocalDate date) {
        return date.atStartOfDay(ZONE).toInstant();
    }
}
