package com.selfheal.orchestrator.api;

import com.selfheal.orchestrator.monitor.MetricsReceiver;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * {@code POST /internal/metrics}: the gateway's request figures, every 2 seconds.
 * Needs the X-Control-Token header (checked by web/ApiTokenFilter before this runs).
 */
@RestController
public class InternalController {

    private final MetricsReceiver receiver;

    public InternalController(MetricsReceiver receiver) {
        this.receiver = receiver;
    }

    @PostMapping("/internal/metrics")
    public ResponseEntity<Map<String, Object>> metrics(@RequestBody Map<String, Object> body) {
        int count = receiver.accept(body);
        return ResponseEntity.ok(Map.of("accepted", count));
    }
}
