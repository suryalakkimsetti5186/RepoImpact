package com.repoimpact.github;

import com.repoimpact.store.AcceptResult;
import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.RunRequest;
import com.repoimpact.store.RunStatus;
import com.repoimpact.store.SourceStore;

import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/**
 * Receives a webhook delivery: checks the signature, decides whether the event matters, records it
 * exactly once, and hands the analysis to a worker so GitHub gets its answer quickly (GitHub gives up
 * after 10 seconds).
 */
public class WebhookService {

    private final String secret;
    private final Set<String> allowedRepositories;
    private final AnalysisStore store;
    private final ImpactJob job;
    private final Executor executor;
    private final SourceStore sources;

    /**
     * @param secret              the webhook secret; when empty every request is refused
     * @param allowedRepositories lower-case {@code owner/name} values; empty allows every repository
     */
    public WebhookService(String secret, Set<String> allowedRepositories, AnalysisStore store, ImpactJob job,
                          Executor executor) {
        this(secret, allowedRepositories, store, job, executor, SourceStore.NONE);
    }

    /**
     * @param sources where the head repository of pull request deliveries is kept; written before the delivery is
     *                accepted, so a run never exists without its source on record
     */
    public WebhookService(String secret, Set<String> allowedRepositories, AnalysisStore store, ImpactJob job,
                          Executor executor, SourceStore sources) {
        this.sources = sources;
        this.secret = secret == null ? "" : secret;
        this.allowedRepositories = allowedRepositories;
        this.store = store;
        this.job = job;
        this.executor = executor;
    }

    public WebhookResult handle(String eventName, String deliveryId, String signature, byte[] body) {
        if (secret.isEmpty()) {
            return result(WebhookResult.Outcome.NOT_CONFIGURED, "Webhook secret is not configured", null);
        }
        // Authenticate before looking at anything else in the request.
        if (!WebhookSignature.verify(secret, body, signature)) {
            return result(WebhookResult.Outcome.UNAUTHORIZED, "Invalid signature", null);
        }
        if (eventName == null || eventName.isBlank()) {
            return result(WebhookResult.Outcome.BAD_REQUEST, "Missing X-GitHub-Event header", null);
        }
        if (eventName.equals("ping")) {
            return result(WebhookResult.Outcome.IGNORED, "pong", null);
        }
        if (!eventName.equals("push") && !eventName.equals("pull_request")) {
            return result(WebhookResult.Outcome.IGNORED, "Event '" + eventName + "' is not analysed", null);
        }
        if (deliveryId == null || deliveryId.isBlank() || deliveryId.length() > 100) {
            return result(WebhookResult.Outcome.BAD_REQUEST, "Missing or invalid X-GitHub-Delivery header", null);
        }

        WebhookPayloadParser.Parsed parsed;
        try {
            parsed = WebhookPayloadParser.parse(eventName, deliveryId, body);
        } catch (InvalidPayloadException e) {
            return result(WebhookResult.Outcome.BAD_REQUEST, e.getMessage(), null);
        }
        if (parsed.event() == null) {
            return result(WebhookResult.Outcome.IGNORED, parsed.ignoredReason(), null);
        }
        WebhookEvent event = parsed.event();
        if (!allowedRepositories.isEmpty() && !allowedRepositories.contains(event.repository().toLowerCase())) {
            return result(WebhookResult.Outcome.IGNORED, "Repository " + event.repository() + " is not enabled", null);
        }

        // Order matters for crash safety: source first, then the durable acceptance, then the hand-over to a worker.
        // A crash after the source is stored but before the run is accepted loses nothing (GitHub never got an answer
        // and the stored source is reused by the redelivery); a crash after acceptance is repaired at start-up by
        // PendingRunDispatcher. The source of a delivery that already exists is never replaced.
        if (parsed.source() != null) {
            sources.save(deliveryId, parsed.source());
        }
        AcceptResult accepted = store.acceptEvent(RunRequest.from(event));
        boolean retry = !accepted.created() && (accepted.status() == RunStatus.FAILED || accepted.status() == RunStatus.INTERRUPTED) && store.requeue(accepted.runId());
        if (!accepted.created() && !retry) {
            return result(WebhookResult.Outcome.DUPLICATE, accepted.sameEvent()
                    ? "This event (same repository, pull request or branch, and commit) was already received"
                    : "Delivery " + deliveryId + " was already received", accepted.runId());
        }
        try {
            executor.execute(() -> job.run(accepted.runId(), event));
        } catch (RejectedExecutionException e) {
            store.fail(accepted.runId(), "Analysis queue is full; redeliver the webhook to retry");
            return result(WebhookResult.Outcome.BUSY, "Too many analyses queued", accepted.runId());
        }
        return result(WebhookResult.Outcome.ACCEPTED, retry ? "Retrying failed analysis" : "Analysis queued", accepted.runId());
    }

    private static WebhookResult result(WebhookResult.Outcome outcome, String message, Long runId) {
        return new WebhookResult(outcome, message, runId);
    }
}
