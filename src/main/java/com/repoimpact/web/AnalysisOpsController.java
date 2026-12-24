package com.repoimpact.web;

import com.repoimpact.ops.CancelService;
import com.repoimpact.ops.OpsService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Phase 7.5d per-analysis operations. Reading follows the Phase 6 rules for {@code /api/analyses/{id}/**} (ADMIN, or a
 * USER who may read the repository); cancelling is ADMIN only. Running work is never cancelled: it answers 409.
 */
@RestController
public class AnalysisOpsController {

    static final int MAX_EVENTS = 500;

    private final OpsService ops;
    private final CancelService cancel;

    public AnalysisOpsController(OpsService ops, CancelService cancel) {
        this.ops = ops;
        this.cancel = cancel;
    }

    @GetMapping("/api/analyses/{id}/status")
    @PreAuthorize("@analysisAccess.canRead(#id)")
    public ResponseEntity<Map<String, Object>> status(@PathVariable("id") long id) {
        return ops.status(id).<ResponseEntity<Map<String, Object>>>map(ResponseEntity::ok).orElseGet(() -> notFound(id));
    }

    @GetMapping("/api/analyses/{id}/retries")
    @PreAuthorize("@analysisAccess.canRead(#id)")
    public ResponseEntity<Map<String, Object>> retries(@PathVariable("id") long id) {
        return ops.retries(id).<ResponseEntity<Map<String, Object>>>map(ResponseEntity::ok).orElseGet(() -> notFound(id));
    }

    @GetMapping("/api/analyses/{id}/events")
    @PreAuthorize("@analysisAccess.canRead(#id)")
    public ResponseEntity<Map<String, Object>> events(@PathVariable("id") long id,
                                                      @RequestParam(value = "limit", defaultValue = "100") int limit) {
        if (limit < 1 || limit > MAX_EVENTS) {
            return error(400, "limit must be between 1 and " + MAX_EVENTS);
        }
        return ops.events(id, limit).<ResponseEntity<Map<String, Object>>>map(ResponseEntity::ok).orElseGet(() -> notFound(id));
    }

    /** Cancels a pending analysis, or the waiting retry of a failed one. The body is optional: {"reason": "..."}. */
    @PostMapping("/api/analyses/{id}/cancel")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Map<String, Object>> cancelAnalysis(@PathVariable("id") long id,
                                                              @RequestBody(required = false) Map<String, Object> body,
                                                              Authentication authentication) {
        String reason = reason(body);
        if (reason != null && reason.length() > CancelService.MAX_REASON) {
            return error(400, "reason must be at most " + CancelService.MAX_REASON + " characters");
        }
        return respond(cancel.cancelAnalysis(id, authentication == null ? null : authentication.getName(), reason));
    }

    /** Cancels a queued test execution. Running executions are not interrupted. */
    @PostMapping("/api/analyses/{id}/test-execution/cancel")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Map<String, Object>> cancelExecution(@PathVariable("id") long id,
                                                               @RequestBody(required = false) Map<String, Object> body,
                                                               Authentication authentication) {
        String reason = reason(body);
        if (reason != null && reason.length() > CancelService.MAX_REASON) {
            return error(400, "reason must be at most " + CancelService.MAX_REASON + " characters");
        }
        return respond(cancel.cancelExecution(id, authentication == null ? null : authentication.getName(), reason));
    }

    private static String reason(Map<String, Object> body) {
        Object r = body == null ? null : body.get("reason");
        return r instanceof String s ? s : null;
    }

    private static ResponseEntity<Map<String, Object>> respond(CancelService.Result r) {
        Map<String, Object> body = r.toMap();
        if (r.outcome().http() >= 400) {
            body.put("error", r.message());
        }
        return ResponseEntity.status(r.outcome().http()).body(body);
    }

    private static ResponseEntity<Map<String, Object>> notFound(long id) {
        return error(404, "Analysis " + id + " not found");
    }

    private static ResponseEntity<Map<String, Object>> error(int status, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", message);
        return ResponseEntity.status(status).body(body);
    }
}
