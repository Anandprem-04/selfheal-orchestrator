package com.selfheal.demo.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Creates and checks signed tokens (standard JWT, HS256).
 *
 * <p>Sessions live in the token, not in this replica's memory, so a customer stays
 * logged in when the gateway moves them to another replica (edge case EC-17). The same
 * secret (AUTH_TOKEN_SECRET) lets payment-java and order-php check tokens too.
 */
@Component
public class TokenService {

    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private final byte[] secret;
    private final long lifetimeSeconds;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Clock clock;

    @Autowired // two constructors: tell Spring which one to use (the other is for tests)
    public TokenService(@Value("${auth.token-secret}") String secret,
                        @Value("${auth.token-lifetime-seconds:3600}") long lifetimeSeconds) {
        this(secret, lifetimeSeconds, Clock.systemUTC());
    }

    TokenService(String secret, long lifetimeSeconds, Clock clock) {
        if (secret == null || secret.length() < 32) {
            throw new IllegalStateException("AUTH_TOKEN_SECRET must be at least 32 characters");
        }
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
        this.lifetimeSeconds = lifetimeSeconds;
        this.clock = clock;
    }

    public String issue(long userId, String username) {
        long now = clock.instant().getEpochSecond();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("sub", String.valueOf(userId));
        payload.put("name", username);
        payload.put("iat", now);
        payload.put("exp", now + lifetimeSeconds);
        try {
            String header = ENCODER.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
            String body = ENCODER.encodeToString(mapper.writeValueAsBytes(payload));
            return header + "." + body + "." + sign(header + "." + body);
        } catch (Exception e) {
            throw new IllegalStateException("Could not create token", e);
        }
    }

    /** The token's claims when the signature is right and it has not expired, otherwise empty. */
    public Optional<Map<String, Object>> verify(String token) {
        if (token == null) {
            return Optional.empty();
        }
        String[] parts = token.split("\\.");
        if (parts.length != 3) {
            return Optional.empty();
        }
        try {
            byte[] expected = sign(parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII);
            if (!MessageDigest.isEqual(expected, parts[2].getBytes(StandardCharsets.US_ASCII))) {
                return Optional.empty();
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> claims = mapper.readValue(DECODER.decode(parts[1]), Map.class);
            Object exp = claims.get("exp");
            if (!(exp instanceof Number n) || n.longValue() < clock.instant().getEpochSecond()) {
                return Optional.empty();
            }
            return Optional.of(claims);
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    public long lifetimeSeconds() {
        return lifetimeSeconds;
    }

    private String sign(String data) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret, "HmacSHA256"));
        return ENCODER.encodeToString(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
    }
}
