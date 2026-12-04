package com.selfheal.orchestrator.chaos;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * {@code POST /api/v1/chaos/{kind}/{replica}}: breaks a replica on purpose (admin only;
 * off unless CHAOS_ENABLED=true). Kinds: crash, freeze, unfreeze, stop, error, slow,
 * hang, leak, reset. See {@link ChaosService}.
 */
@RestController
public class ChaosController {

    private final ChaosService chaos;

    public ChaosController(ChaosService chaos) {
        this.chaos = chaos;
    }

    @PostMapping("/api/v1/chaos/{kind}/{replica}")
    public ResponseEntity<Map<String, Object>> inject(@PathVariable("kind") String kind, @PathVariable("replica") String replica,
                                                      Authentication authentication, HttpServletRequest request) {
        ChaosService.Kind parsed = ChaosService.parse(kind)
                .orElseThrow(() -> new IllegalArgumentException("Unknown chaos kind " + kind
                        + "; use crash, freeze, unfreeze, stop, error, slow, hang, leak or reset"));
        String result = chaos.inject(parsed, replica, authentication.getName(), request.getRemoteAddr());
        return ResponseEntity.ok(Map.of("done", result));
    }
}
