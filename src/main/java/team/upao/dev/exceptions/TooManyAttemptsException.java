package team.upao.dev.exceptions;

import lombok.Getter;

import java.time.Duration;

@Getter
public class TooManyAttemptsException extends RuntimeException {
    private final long retryAfterSeconds;

    public TooManyAttemptsException(Duration wait) {
        super("Demasiados intentos fallidos. Vuelve a probar en " + minutes(wait));
        this.retryAfterSeconds = Math.max(1, wait.toSeconds());
    }

    private static String minutes(Duration wait) {
        long minutes = Math.max(1, Math.ceilDiv(wait.toSeconds(), 60));
        return minutes == 1 ? "1 minuto" : minutes + " minutos";
    }
}
