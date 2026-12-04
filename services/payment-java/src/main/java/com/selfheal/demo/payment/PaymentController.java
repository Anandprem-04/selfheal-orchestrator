package com.selfheal.demo.payment;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.net.InetAddress;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * POST /api/payments  {"order_id": 12}  with headers Authorization and Idempotency-Key
 * GET  /api/payments/{id}
 * GET  /health        {"status":"UP","version":"..."}  (the URL the orchestrator checks)
 *
 * <p><b>Pay once, whatever happens.</b> A customer who presses Pay again after a
 * timeout sends the same Idempotency-Key; the second request returns the first
 * payment instead of charging again (edge case EC-21). The order row is locked while
 * paying, so two replicas can never pay the same order at the same time.
 */
@RestController
public class PaymentController {

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final TokenVerifier tokens;
    private final String version;
    private final String servedBy;

    public PaymentController(JdbcTemplate db, TransactionTemplate tx, TokenVerifier tokens,
                             @Value("${app.version:1.0.0}") String version) {
        this.db = db;
        this.tx = tx;
        this.tokens = tokens;
        this.version = version;
        this.servedBy = hostname();
    }

    /** The health URL: checks only that this process can answer, never the database (health contract rule 4). */
    @GetMapping("/health")
    public Map<String, Object> health() {
        return Map.of("status", "UP", "version", version);
    }

    public record PayRequest(Long order_id) {
    }

    @PostMapping("/api/payments")
    public ResponseEntity<Map<String, Object>> pay(@RequestHeader(name = "Authorization", required = false) String authorization,
                                                   @RequestHeader(name = "Idempotency-Key", required = false) String key,
                                                   @RequestBody PayRequest request) {
        Optional<Long> user = tokens.userId(authorization);
        if (user.isEmpty()) {
            return error(401, "missing, wrong or expired token");
        }
        if (key == null || key.isBlank() || key.length() > 80) {
            return error(400, "the Idempotency-Key header is required (up to 80 characters), so a repeated Pay is not charged twice");
        }
        if (request == null || request.order_id() == null) {
            return error(400, "order_id is required");
        }
        return tx.execute(status -> {
            List<Map<String, Object>> orders = db.queryForList(
                    "SELECT o.id, o.user_id, o.status, o.total_paise, o.currency, u.email FROM orders o "
                            + "JOIN users u ON u.id = o.user_id WHERE o.id = ? FOR UPDATE OF o", request.order_id());
            if (orders.isEmpty() || ((Number) orders.get(0).get("user_id")).longValue() != user.get()) {
                return error(404, "order not found");
            }
            Map<String, Object> order = orders.get(0);
            List<Map<String, Object>> previous = db.queryForList(
                    "SELECT id, order_id, amount_paise, status, provider_ref, served_by, created_at FROM payments "
                            + "WHERE idempotency_key = ?", key);
            if (!previous.isEmpty()) {
                if (((Number) previous.get(0).get("order_id")).longValue() != request.order_id()) {
                    return error(409, "this Idempotency-Key was already used for another order");
                }
                Map<String, Object> body = new LinkedHashMap<>(previous.get(0));
                body.put("replayed", true);
                body.put("served_by", servedBy);
                return ResponseEntity.ok(body);
            }
            if (!"PENDING".equals(order.get("status"))) {
                return error(409, "order is already " + String.valueOf(order.get("status")).toLowerCase(java.util.Locale.ROOT));
            }
            long amount = ((Number) order.get("total_paise")).longValue();
            String providerRef = "demo-" + UUID.randomUUID();
            Long paymentId = db.queryForObject(
                    "INSERT INTO payments (order_id, idempotency_key, amount_paise, currency, status, provider_ref, served_by) "
                            + "VALUES (?, ?, ?, ?, 'SUCCEEDED', ?, ?) RETURNING id",
                    Long.class, request.order_id(), key, amount, order.get("currency"), providerRef, servedBy);
            db.update("UPDATE orders SET status = 'PAID', updated_at = now() WHERE id = ?", request.order_id());
            db.update("INSERT INTO notifications (kind, recipient, subject, body) VALUES ('PAYMENT_RECEIVED', ?, ?, ?)",
                    order.get("email"), "Payment received for order " + request.order_id(),
                    String.format(java.util.Locale.ROOT, "We received %.2f %s. Reference %s.", amount / 100.0,
                            order.get("currency"), providerRef));
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("id", paymentId);
            body.put("order_id", request.order_id());
            body.put("amount_paise", amount);
            body.put("status", "SUCCEEDED");
            body.put("provider_ref", providerRef);
            body.put("replayed", false);
            body.put("served_by", servedBy);
            return ResponseEntity.status(201).body(body);
        });
    }

    @GetMapping("/api/payments/{id}")
    public ResponseEntity<Map<String, Object>> get(@RequestHeader(name = "Authorization", required = false) String authorization,
                                                   @PathVariable("id") long id) {
        Optional<Long> user = tokens.userId(authorization);
        if (user.isEmpty()) {
            return error(401, "missing, wrong or expired token");
        }
        List<Map<String, Object>> rows = db.queryForList(
                "SELECT p.id, p.order_id, p.amount_paise, p.status, p.provider_ref, p.served_by, p.created_at "
                        + "FROM payments p JOIN orders o ON o.id = p.order_id WHERE p.id = ? AND o.user_id = ?", id, user.get());
        return rows.isEmpty() ? error(404, "payment not found") : ResponseEntity.ok(rows.get(0));
    }

    private static ResponseEntity<Map<String, Object>> error(int status, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", message);
        return ResponseEntity.status(status).body(body);
    }

    private static String hostname() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "unknown";
        }
    }
}
