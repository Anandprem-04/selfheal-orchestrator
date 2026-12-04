package com.selfheal.orchestrator.api;

import com.selfheal.orchestrator.decide.EstimateStore;
import com.selfheal.orchestrator.store.RecordStore;
import com.selfheal.orchestrator.store.Records;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * History from the records database, for the dashboard and for research data.
 *
 * <table>
 *   <tr><td>GET /api/v1/decisions?service=&amp;limit=</td><td>repair decisions with every option and its cost</td></tr>
 *   <tr><td>GET /api/v1/alerts?limit=</td><td>recent alerts</td></tr>
 *   <tr><td>GET /api/v1/preflight</td><td>open configuration problems</td></tr>
 *   <tr><td>GET /api/v1/deployments?limit=</td><td>version changes</td></tr>
 *   <tr><td>GET /api/v1/estimates</td><td>the learned T and p per service and action</td></tr>
 *   <tr><td>GET /api/v1/audit?limit=</td><td>logins, chaos tests and operator actions (admin only)</td></tr>
 * </table>
 */
@RestController
@RequestMapping("/api/v1")
public class RecordsApiController {

    private static final int MAX_LIMIT = 500;

    private final RecordStore store;
    private final EstimateStore estimates;

    public RecordsApiController(RecordStore store, EstimateStore estimates) {
        this.store = store;
        this.estimates = estimates;
    }

    @GetMapping("/decisions")
    public List<Records.Decision> decisions(@RequestParam(name = "service", required = false) String service,
                                            @RequestParam(name = "limit", defaultValue = "50") int limit) {
        return store.recentDecisions(service == null || service.isBlank() ? null : service, clamp(limit));
    }

    @GetMapping("/alerts")
    public List<Records.AlertRow> alerts(@RequestParam(name = "limit", defaultValue = "50") int limit) {
        return store.recentAlerts(clamp(limit));
    }

    @GetMapping("/preflight")
    public List<Records.PreflightRow> preflight() {
        return store.openPreflight();
    }

    @GetMapping("/deployments")
    public List<Records.Deployment> deployments(@RequestParam(name = "limit", defaultValue = "20") int limit) {
        return store.recentDeployments(clamp(limit));
    }

    @GetMapping("/estimates")
    public List<EstimateStore.Row> estimates() {
        return estimates.all();
    }

    @GetMapping("/audit")
    public List<Records.Audit> audit(@RequestParam(name = "limit", defaultValue = "100") int limit) {
        return store.recentAudit(clamp(limit));
    }

    private static int clamp(int limit) {
        return Math.max(1, Math.min(MAX_LIMIT, limit));
    }
}
