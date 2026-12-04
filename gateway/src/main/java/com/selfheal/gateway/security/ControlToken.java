package com.selfheal.gateway.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Checks the {@code X-Control-Token} header on the control port (security risk SEC-04).
 *
 * <p>The comparison takes the same time whether the first or the last character is
 * wrong, so the token cannot be guessed by measuring response times.
 */
public final class ControlToken {

    public static final String HEADER = "X-Control-Token";

    private final byte[] expected;

    public ControlToken(String token) {
        this.expected = token.getBytes(StandardCharsets.UTF_8);
    }

    public boolean matches(String presented) {
        if (presented == null) {
            return false;
        }
        return MessageDigest.isEqual(expected, presented.getBytes(StandardCharsets.UTF_8));
    }

    /** The token value, needed by the metrics reporter to call the orchestrator. */
    public String value() {
        return new String(expected, StandardCharsets.UTF_8);
    }
}
