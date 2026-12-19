package com.repoimpact.web;

import com.repoimpact.pr.GitHubApiException;
import com.repoimpact.pr.PrCommentService;
import com.repoimpact.pr.PrCommentState;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Phase 7.3 endpoints for the RepoImpact comment on a pull request. Reading follows the Phase 6 rules for
 * {@code /api/analyses/{id}/**}; publishing is ADMIN only. Publishing is synchronous and bounded in time. Nothing
 * posts comments automatically in this milestone.
 */
@RestController
public class PrCommentController {

    static final long DEFAULT_RETRY_SECONDS = 30;

    private final PrCommentService service;

    public PrCommentController(PrCommentService service) {
        this.service = service;
    }

    @GetMapping("/api/analyses/{id}/pr-comment")
    @PreAuthorize("@analysisAccess.canRead(#id)")
    public ResponseEntity<Map<String, Object>> status(@PathVariable("id") long id) {
        Optional<PrCommentState> state = service.state(id);
        if (state.isEmpty()) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("error", "No pull request comment has been posted or attempted for analysis " + id);
            body.put("status", "NOT_POSTED");
            body.put("commentsEnabled", service.enabled());
            return ResponseEntity.status(404).body(body);
        }
        PrCommentState s = state.get();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("analysisId", id);
        body.put("commentsEnabled", service.enabled());
        body.put("repository", s.repository());
        body.put("prNumber", s.prNumber());
        body.put("status", s.status().name());
        body.put("commentUrl", s.commentUrl());
        body.put("lastAnalysisId", s.analysisId());
        body.put("headSha", s.headSha());
        body.put("attempts", s.attempts());
        body.put("lastError", s.error());
        body.put("updatedAt", s.updatedAt().toString());
        return ResponseEntity.ok(body);
    }

    @PostMapping("/api/analyses/{id}/pr-comment")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Map<String, Object>> publish(@PathVariable("id") long id) {
        try {
            PrCommentService.Result r = service.publish(id);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("analysisId", id);
            body.put("outcome", r.outcome().name());
            body.put("reason", r.reason());
            body.put("commentUrl", r.commentUrl());
            return ResponseEntity.ok(body);
        } catch (PrCommentService.AnalysisNotFoundException e) {
            return error(404, e.getMessage(), null);
        } catch (PrCommentService.AnalysisNotReadyException e) {
            return error(409, e.getMessage(), null);
        } catch (GitHubApiException e) {
            return switch (e.kind()) {
                case RATE_LIMITED, TEMPORARY_FAILURE, NOT_CONFIGURED -> error(503, e.getMessage(),
                        e.retryAfterSeconds() > 0 ? e.retryAfterSeconds() : DEFAULT_RETRY_SECONDS);
                default -> error(502, e.getMessage(), null);
            };
        }
    }

    private static ResponseEntity<Map<String, Object>> error(int status, String message, Long retryAfterSeconds) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", message);
        ResponseEntity.BodyBuilder b = ResponseEntity.status(status);
        if (retryAfterSeconds != null) {
            b = b.header("Retry-After", String.valueOf(retryAfterSeconds));
        }
        return b.body(body);
    }
}
