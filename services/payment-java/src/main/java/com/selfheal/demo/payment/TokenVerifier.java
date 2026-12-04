package com.selfheal.demo.payment;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;

/**
 * Checks tokens issued by auth-java (JWT, HS256, shared AUTH_TOKEN_SECRET). Every
 * replica can check any token, so no replica keeps sessions in memory (EC-17).
 */
@Component
public class TokenVerifier {

    private final byte[] secret;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Clock clock;

    @Autowired // two constructors: tell Spring which one to use (the other is for tests)
    public TokenVerifier(@Value("${auth.token-secret}") String secret) {
        this(secret, Clock.systemUTC());
    }

    TokenVerifier(String secret, Clock clock) {
        if (secret == null || secret.length() < 32) {
            throw new IllegalStateException("AUTH_TOKEN_SECRET must be at least 32 characters");
        }
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
        this.clock = clock;
    }

    /** The user id from a valid "Bearer ..." header, or empty. */
    public Optional<Long> userId(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            return Optional.empty();
        }
        String[] parts = authorization.substring(7).trim().split("\\.");
        if (parts.length != 3) {
            return Optional.empty();
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            String expected = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(mac.doFinal((parts[0] + "." + parts[1]).getBytes(StandardCharsets.UTF_8)));
            if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII), parts[2].getBytes(StandardCharsets.US_ASCII))) {
                return Optional.empty();
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> claims = mapper.readValue(Base64.getUrlDecoder().decode(parts[1]), Map.class);
            if (!(claims.get("exp") instanceof Number exp) || exp.longValue() < clock.instant().getEpochSecond()) {
                return Optional.empty();
            }
            return Optional.of(Long.parseLong(String.valueOf(claims.get("sub"))));
        } catch (Exception e) {
            return Optional.empty();
        }
    }
}
