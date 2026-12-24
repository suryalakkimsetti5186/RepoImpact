package com.repoimpact.web;

import com.repoimpact.github.WebhookResult;
import com.repoimpact.github.WebhookService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Endpoint for GitHub webhooks. The body is taken as raw bytes because the signature is computed over
 * exactly what GitHub sent; parsing it first and re-serialising would break the check.
 */
@RestController
public class GitHubWebhookController {

    private final WebhookService service;

    public GitHubWebhookController(WebhookService service) {
        this.service = service;
    }

    @PostMapping("/api/webhooks/github")
    public ResponseEntity<Map<String, Object>> receive(
            @RequestHeader(value = "X-GitHub-Event", required = false) String event,
            @RequestHeader(value = "X-GitHub-Delivery", required = false) String delivery,
            @RequestHeader(value = "X-Hub-Signature-256", required = false) String signature,
            @RequestBody byte[] body) {
        WebhookResult result = service.handle(event, delivery, signature, body);
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("status", result.outcome().name());
        json.put("message", result.message());
        if (result.runId() != null) {
            json.put("runId", result.runId());
        }
        return ResponseEntity.status(result.outcome().httpStatus()).body(json);
    }
}
