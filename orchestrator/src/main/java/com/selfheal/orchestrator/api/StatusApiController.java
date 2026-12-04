package com.selfheal.orchestrator.api;

import com.selfheal.orchestrator.api.dto.ServiceStatus;
import com.selfheal.orchestrator.api.dto.SystemHealth;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * The status API (architecture Part 2.3). Versioned: a future breaking change becomes
 * /api/v2 while /api/v1 keeps working.
 *
 * <table>
 *   <tr><td>GET /api/v1/health</td><td>one summary for the whole system</td></tr>
 *   <tr><td>GET /api/v1/services</td><td>every service with its replicas</td></tr>
 *   <tr><td>GET /api/v1/services/{name}</td><td>one service</td></tr>
 *   <tr><td>GET /api/v1/services/{name}/replicas/{id}</td><td>one replica</td></tr>
 *   <tr><td>POST /api/v1/services/{name}/check</td><td>check every replica now and return fresh results</td></tr>
 * </table>
 * A replica that does not answer never causes an error: it appears with
 * {@code reachable: false} and {@code data: {}}, and the answer is still HTTP 200.
 * Only an unknown service or replica gives 404.
 */
@RestController
@RequestMapping("/api/v1")
public class StatusApiController {

    private final StatusService status;

    public StatusApiController(StatusService status) {
        this.status = status;
    }

    @GetMapping("/health")
    public SystemHealth health() {
        return status.health();
    }

    @GetMapping("/services")
    public List<ServiceStatus> services() {
        return status.services();
    }

    @GetMapping("/services/{name}")
    public ResponseEntity<?> service(@PathVariable("name") String name) {
        return status.service(name).<ResponseEntity<?>>map(ResponseEntity::ok)
                .orElseGet(() -> notFound("Unknown service " + name));
    }

    @GetMapping("/services/{name}/replicas/{id}")
    public ResponseEntity<?> replica(@PathVariable("name") String name, @PathVariable("id") String id) {
        return status.replica(name, id).<ResponseEntity<?>>map(ResponseEntity::ok)
                .orElseGet(() -> notFound("Unknown replica " + id + " of service " + name));
    }

    @PostMapping("/services/{name}/check")
    public ResponseEntity<?> checkNow(@PathVariable("name") String name) {
        return status.checkNow(name).<ResponseEntity<?>>map(ResponseEntity::ok)
                .orElseGet(() -> notFound("Unknown service " + name));
    }

    static ResponseEntity<Map<String, Object>> notFound(String message) {
        return ResponseEntity.status(404).body(Map.of("error", message, "status", 404));
    }
}
