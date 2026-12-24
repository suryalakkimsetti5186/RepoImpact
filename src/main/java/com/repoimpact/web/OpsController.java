package com.repoimpact.web;

import com.repoimpact.metrics.Family;
import com.repoimpact.metrics.PrometheusFormat;
import com.repoimpact.ops.OpsMetrics;
import com.repoimpact.ops.OpsService;
import com.repoimpact.ops.OpsSettings;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Phase 7.5d operational endpoints. ADMIN only (the security rule for /api/ops/** and, again, the method rule). They
 * expose counts, ids, statuses and times, never repository names, commit ids, tokens or error text.
 */
@RestController
public class OpsController {

    private final OpsService ops;
    private final OpsMetrics metrics;
    private final OpsSettings settings;

    public OpsController(OpsService ops, OpsMetrics metrics, OpsSettings settings) {
        this.ops = ops;
        this.metrics = metrics;
        this.settings = settings;
    }

    @GetMapping("/api/ops/jobs")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Map<String, Object>> jobs(@RequestParam(value = "kind", required = false) String kind,
                                                    @RequestParam(value = "status", required = false) String status,
                                                    @RequestParam(value = "limit", defaultValue = "50") int limit) {
        try {
            return ResponseEntity.ok(ops.jobs(kind, status, limit));
        } catch (OpsService.InvalidFilterException e) {
            return error(400, "The request is invalid.");
        }
    }

    @GetMapping("/api/ops/health")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Map<String, Object>> health() {
        return ResponseEntity.ok(ops.health());
    }

    @GetMapping("/api/ops/metrics")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Map<String, Object>> metricsJson() {
        if (!settings.metricsEnabled()) {
            return error(404, "Metrics are disabled.");
        }
        List<Map<String, Object>> families = new ArrayList<>();
        for (Family f : metrics.scrape()) {
            List<Map<String, Object>> samples = new ArrayList<>();
            for (Family.Sample s : f.samples()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("name", f.name() + s.suffix());
                m.put("labels", s.labels());
                m.put("value", s.value());
                samples.add(m);
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", f.name());
            m.put("type", f.type());
            m.put("help", f.help());
            m.put("source", f.source());
            m.put("samples", samples);
            families.add(m);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("generatedAt", Instant.now().toString());
        body.put("instance", metrics.instanceId());
        body.put("note", "Families with source 'instance' are counted in this process and reset on restart; "
                + "families with source 'database' are read from the shared database at scrape time.");
        body.put("families", families);
        return ResponseEntity.ok(body);
    }

    @GetMapping(value = "/api/ops/metrics/prometheus", produces = "text/plain;version=0.0.4;charset=utf-8")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<String> metricsText() {
        if (!settings.metricsEnabled()) {
            return ResponseEntity.status(404).contentType(MediaType.TEXT_PLAIN).body("Metrics are disabled.\n");
        }
        return ResponseEntity.ok().header("Content-Type", PrometheusFormat.CONTENT_TYPE)
                .body(PrometheusFormat.render(metrics.scrape()));
    }

    private static ResponseEntity<Map<String, Object>> error(int status, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", message);
        return ResponseEntity.status(status).body(body);
    }
}
