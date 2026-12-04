package com.selfheal.demo.auth;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TokenServiceTest {

    private static final String SECRET = "0123456789abcdef0123456789abcdef";

    @Test
    void issuedTokenVerifies() {
        TokenService tokens = new TokenService(SECRET, 3600, Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC));
        String token = tokens.issue(7, "priya");
        assertEquals("7", tokens.verify(token).orElseThrow().get("sub"));
        assertEquals("priya", tokens.verify(token).orElseThrow().get("name"));
    }

    @Test
    void tamperedOrExpiredTokensFail() {
        TokenService tokens = new TokenService(SECRET, 60, Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC));
        String token = tokens.issue(7, "priya");
        assertTrue(tokens.verify(token.substring(0, token.length() - 2) + "xx").isEmpty());
        TokenService later = new TokenService(SECRET, 60, Clock.fixed(Instant.parse("2026-01-01T00:02:00Z"), ZoneOffset.UTC));
        assertTrue(later.verify(token).isEmpty());
        assertTrue(tokens.verify("not.a.token").isEmpty());
        assertTrue(tokens.verify(null).isEmpty());
    }

    @Test
    void shortSecretIsRefused() {
        assertThrows(IllegalStateException.class, () -> new TokenService("short", 60, Clock.systemUTC()));
    }

    @Test
    void bearerHeaderIsRead() {
        assertEquals("abc", AuthController.bearer("Bearer abc"));
        assertEquals(null, AuthController.bearer("Basic abc"));
    }
}
