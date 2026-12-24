package team.upao.dev.auth.service;

import org.junit.jupiter.api.Test;
import team.upao.dev.exceptions.TooManyAttemptsException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.*;

class LoginAttemptLimiterTest {
    private Instant now = Instant.parse("2026-01-01T12:00:00Z");
    private final LoginAttemptLimiter limiter = new LoginAttemptLimiter(new Clock() {
        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    });

    private void fail(String user, String ip, int times) {
        for (int i = 0; i < times; i++) limiter.register(user, ip);
    }

    @Test
    void blocksAfterFiveFailuresAndReleasesWithTime() {
        fail("admin", "1.1.1.1", 5);
        var blocked = assertThrows(TooManyAttemptsException.class, () -> limiter.register("ADMIN", "1.1.1.1"));
        assertTrue(blocked.getMessage().contains("5 minutos"), blocked.getMessage());
        assertEquals(300, blocked.getRetryAfterSeconds());

        now = now.plus(Duration.ofMinutes(5));
        assertDoesNotThrow(() -> limiter.register("admin", "1.1.1.1"));
    }

    @Test
    void anotherPlaceOrUserIsNotAffected() {
        fail("admin", "1.1.1.1", 5);
        assertDoesNotThrow(() -> limiter.register("admin", "2.2.2.2"));
        assertDoesNotThrow(() -> limiter.register("cajero", "1.1.1.1"));
    }

    @Test
    void successStartsOver() {
        fail("admin", "1.1.1.1", 4);
        limiter.succeeded("admin", "1.1.1.1");
        assertDoesNotThrow(() -> fail("admin", "1.1.1.1", 5));
    }

    @Test
    void changingIpDoesNotAllowUnlimitedAttempts() {
        for (int i = 0; i < LoginAttemptLimiter.MAX_PER_USER; i++) limiter.register("admin", "10.0.0." + i);
        assertThrows(TooManyAttemptsException.class, () -> limiter.register("admin", "10.0.1.1"));
    }

    @Test
    void attackFromElsewhereDoesNotLockOutAKnownPlace() {
        limiter.succeeded("admin", "restaurante");
        for (int i = 0; i < LoginAttemptLimiter.MAX_PER_USER; i++) limiter.register("admin", "10.0.0." + i);
        assertDoesNotThrow(() -> limiter.register("admin", "restaurante"));
    }
}
