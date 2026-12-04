package com.selfheal.demo.payment;

import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TokenVerifierTest {

    private static final String SECRET = "0123456789abcdef0123456789abcdef";
    private static final Clock CLOCK = Clock.fixed(Instant.ofEpochSecond(1_000), ZoneOffset.UTC);

    private static String token(String payloadJson) throws Exception {
        Base64.Encoder enc = Base64.getUrlEncoder().withoutPadding();
        String head = enc.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        String body = enc.encodeToString(payloadJson.getBytes(StandardCharsets.UTF_8));
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return head + "." + body + "." + enc.encodeToString(mac.doFinal((head + "." + body).getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void validTokenGivesUserId() throws Exception {
        TokenVerifier verifier = new TokenVerifier(SECRET, CLOCK);
        assertEquals(7L, (long) verifier.userId("Bearer " + token("{\"sub\":\"7\",\"exp\":2000}")).orElseThrow());
    }

    @Test
    void expiredWrongOrMissingTokensFail() throws Exception {
        TokenVerifier verifier = new TokenVerifier(SECRET, CLOCK);
        assertTrue(verifier.userId("Bearer " + token("{\"sub\":\"7\",\"exp\":999}")).isEmpty());
        assertTrue(verifier.userId("Bearer " + token("{\"sub\":\"7\",\"exp\":2000}") + "x").isEmpty());
        assertTrue(verifier.userId(null).isEmpty());
        assertTrue(verifier.userId("Basic abc").isEmpty());
    }
}
