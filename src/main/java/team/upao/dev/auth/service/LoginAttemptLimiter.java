package team.upao.dev.auth.service;

import org.springframework.stereotype.Component;
import team.upao.dev.exceptions.TooManyAttemptsException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Frena a quien prueba contraseñas. Tras cinco fallos seguidos hay que esperar, pero solo desde
 * esa IP. Un tope por usuario, más alto, cubre a quien cambie de IP; no se aplica desde donde ese
 * usuario ya entró, para que nadie deje fuera al personal fallando a propósito desde otro lugar.
 * Vive en memoria porque hay una sola instancia del servidor.
 */
@Component
public class LoginAttemptLimiter {
    static final int MAX_PER_CLIENT = 5;
    static final int MAX_PER_USER = 50;
    static final Duration WINDOW = Duration.ofMinutes(5);
    private static final int MAX_TRACKED = 10_000;

    private record Attempts(int count, Instant until) {}

    private final Clock clock;
    /** Acotado: probar miles de usuarios inventados no agota la memoria. */
    private final Map<String, Attempts> attempts = bounded();
    /** Usuario e IP que ya entraron alguna vez desde que arrancó el servidor. */
    private final Map<String, Boolean> known = bounded();

    private static <T> Map<String, T> bounded() {
        return new LinkedHashMap<>() {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, T> eldest) {
                return size() > MAX_TRACKED;
            }
        };
    }

    public LoginAttemptLimiter() {
        this(Clock.systemUTC());
    }

    LoginAttemptLimiter(Clock clock) {
        this.clock = clock;
    }

    /** Cuenta el intento antes de comprobar la contraseña: enviar muchos a la vez no evade el tope. */
    public synchronized void register(String username, String ip) {
        checkLimit(clientKey(username, ip), MAX_PER_CLIENT);
        increment(clientKey(username, ip));
        if (known.containsKey(clientKey(username, ip))) return;

        checkLimit(userKey(username), MAX_PER_USER);
        increment(userKey(username));
    }

    public synchronized void succeeded(String username, String ip) {
        attempts.remove(clientKey(username, ip));
        known.put(clientKey(username, ip), true);
    }

    private void checkLimit(String key, int max) {
        Attempts current = current(key);
        if (current != null && current.count() >= max) {
            throw new TooManyAttemptsException(Duration.between(clock.instant(), current.until()));
        }
    }

    private void increment(String key) {
        Attempts current = current(key);
        attempts.put(key, current == null
                ? new Attempts(1, clock.instant().plus(WINDOW))
                : new Attempts(current.count() + 1, current.until()));
    }

    private Attempts current(String key) {
        Attempts found = attempts.get(key);
        if (found == null || clock.instant().isBefore(found.until())) return found;
        attempts.remove(key);
        return null;
    }

    private static String userKey(String username) {
        return username.toLowerCase(Locale.ROOT);
    }

    private static String clientKey(String username, String ip) {
        return userKey(username) + "\n" + ip;
    }
}
