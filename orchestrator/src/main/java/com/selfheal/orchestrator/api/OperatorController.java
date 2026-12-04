package com.selfheal.orchestrator.api;

import com.selfheal.orchestrator.chaos.ChaosService;
import com.selfheal.orchestrator.core.Engine;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Actions a person takes on the dashboard. Every one is recorded in the audit table.
 *
 * <table>
 *   <tr><td>GET /api/v1/me</td><td>who is logged in, and whether chaos tests are on</td></tr>
 *   <tr><td>POST /api/v1/brake/resume</td><td>admin: release the shared-failure brake</td></tr>
 *   <tr><td>POST /api/v1/services/{name}/replicas/{id}/retry</td><td>admin: clear needs-attention and try again</td></tr>
 * </table>
 */
@RestController
@RequestMapping("/api/v1")
public class OperatorController {

    private final Engine engine;
    private final ChaosService chaos;

    public OperatorController(Engine engine, ChaosService chaos) {
        this.engine = engine;
        this.chaos = chaos;
    }

    @GetMapping("/me")
    public Map<String, Object> me(Authentication authentication) {
        List<String> roles = authentication.getAuthorities().stream().map(GrantedAuthority::getAuthority).toList();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("user", authentication.getName());
        body.put("roles", roles);
        body.put("admin", roles.contains("ROLE_ADMIN"));
        body.put("chaos_enabled", chaos.enabled());
        return body;
    }

    @PostMapping("/brake/resume")
    public Map<String, Object> resume(Authentication authentication, HttpServletRequest request) {
        engine.resumeRepairs(authentication.getName(), request.getRemoteAddr());
        return Map.of("resumed", true);
    }

    @PostMapping("/services/{name}/replicas/{id}/retry")
    public ResponseEntity<Map<String, Object>> retry(@PathVariable("name") String name, @PathVariable("id") String id,
                                                     Authentication authentication, HttpServletRequest request) {
        if (!engine.retry(id, authentication.getName(), request.getRemoteAddr())) {
            return StatusApiController.notFound("Unknown replica " + id);
        }
        return ResponseEntity.ok(Map.of("retrying", id));
    }
}
