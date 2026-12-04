package com.selfheal.demo.auth;

import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.InetAddress;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * POST /api/auth/login  {"username": "...", "password": "..."}  gives a token.
 * GET  /api/auth/me     with "Authorization: Bearer <token>" gives the user.
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final JdbcTemplate db;
    private final TokenService tokens;
    private final BCryptPasswordEncoder passwords = new BCryptPasswordEncoder();
    private final String servedBy;

    public AuthController(JdbcTemplate db, TokenService tokens) {
        this.db = db;
        this.tokens = tokens;
        this.servedBy = hostname();
    }

    public record LoginRequest(String username, String password) {
    }

    @PostMapping("/login")
    public ResponseEntity<Map<String, Object>> login(@RequestBody LoginRequest request) {
        if (request.username() == null || request.password() == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "username and password are required"));
        }
        List<Map<String, Object>> rows = db.queryForList(
                "SELECT id, username, password_hash, full_name, role FROM users WHERE username = ? AND active",
                request.username().trim().toLowerCase(java.util.Locale.ROOT));
        if (rows.isEmpty() || !passwords.matches(request.password(), (String) rows.get(0).get("password_hash"))) {
            return ResponseEntity.status(401).body(Map.of("error", "wrong username or password"));
        }
        Map<String, Object> user = rows.get(0);
        long id = ((Number) user.get("id")).longValue();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("token", tokens.issue(id, (String) user.get("username")));
        body.put("expires_in", tokens.lifetimeSeconds());
        body.put("user", Map.of("id", id, "username", user.get("username"), "full_name", user.get("full_name"),
                "role", user.get("role")));
        body.put("served_by", servedBy);
        return ResponseEntity.ok(body);
    }

    @GetMapping("/me")
    public ResponseEntity<Map<String, Object>> me(@RequestHeader(name = "Authorization", required = false) String authorization) {
        Optional<Map<String, Object>> claims = tokens.verify(bearer(authorization));
        if (claims.isEmpty()) {
            return ResponseEntity.status(401).body(Map.of("error", "missing, wrong or expired token"));
        }
        return ResponseEntity.ok(Map.of("user_id", claims.get().get("sub"), "username", claims.get().get("name"),
                "served_by", servedBy));
    }

    static String bearer(String header) {
        return header != null && header.startsWith("Bearer ") ? header.substring(7).trim() : null;
    }

    private static String hostname() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "unknown";
        }
    }
}
