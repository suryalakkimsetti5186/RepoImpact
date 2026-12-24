package com.repoimpact.github;

import com.repoimpact.github.WebhookResult.Outcome;
import com.repoimpact.impact.CommitImpact;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemoryWorkflowHistory;
import com.repoimpact.store.RunRequest;
import com.repoimpact.store.RunStatus;
import com.repoimpact.store.WorkflowEvent;
import com.repoimpact.store.WorkflowKind;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.repoimpact.github.WebhookPayloadParserTest.A;
import static com.repoimpact.github.WebhookPayloadParserTest.B;
import static com.repoimpact.github.WebhookPayloadParserTest.pullRequest;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 7.5a: the same pull request and head commit is one event, whatever delivery id GitHub sends it under, and a run
 * that someone else already changed is never overwritten by a late worker.
 */
class WebhookEventIdempotencyTest {

    private static final String SECRET = "s3cret";

    private final InMemoryWorkflowHistory history = new InMemoryWorkflowHistory();
    private final InMemoryAnalysisStore store = new InMemoryAnalysisStore(Clock.systemUTC(), history);
    private final List<Long> analysed = Collections.synchronizedList(new ArrayList<>());
    private final ImpactJob job = new ImpactJob(null, null) {
        @Override
        public void run(long runId, WebhookEvent event) {
            analysed.add(runId);
        }
    };
    private final WebhookService service = new WebhookService(SECRET, Set.of(), store, job, Runnable::run);

    private WebhookResult send(String delivery, String head) {
        byte[] body = pullRequest("synchronize", 3, A, head).getBytes(StandardCharsets.UTF_8);
        return service.handle("pull_request", delivery, WebhookSignature.sign(SECRET, body), body);
    }

    @Test
    void aSecondDeliveryOfTheSameEventIsADuplicateAndIsNotAnalysedAgain() {
        WebhookResult first = send("d1", B);
        WebhookResult second = send("d2", B);

        assertEquals(Outcome.ACCEPTED, first.outcome());
        assertEquals(Outcome.DUPLICATE, second.outcome());
        assertEquals(first.runId(), second.runId());
        assertTrue(second.message().contains("event"), second.message());
        assertEquals(List.of(first.runId()), analysed);
    }

    @Test
    void theSameDeliveryIdKeepsItsOwnMessage() {
        send("d1", B);
        WebhookResult again = send("d1", B);
        assertEquals(Outcome.DUPLICATE, again.outcome());
        assertTrue(again.message().contains("Delivery d1"), again.message());
    }

    @Test
    void aCompletedEventSentAgainForExampleWhenReopenedIsNotAnalysedAgain() {
        WebhookResult first = send("d1", B);
        store.complete(first.runId(), new CommitImpact(new com.repoimpact.git.ChangeSet(List.of(), List.of(), List.of(), List.of()),
                List.of()));

        WebhookResult again = send("d2", B);

        assertEquals(Outcome.DUPLICATE, again.outcome());
        assertEquals(1, analysed.size());
        assertEquals(RunStatus.COMPLETED, store.find(first.runId()).orElseThrow().status());
    }

    @Test
    void aNewHeadCommitOfTheSamePullRequestIsANewEvent() {
        WebhookResult first = send("d1", B);
        WebhookResult second = send("d2", "c".repeat(40));
        assertEquals(Outcome.ACCEPTED, second.outcome());
        assertFalse(first.runId().equals(second.runId()));
        assertEquals(2, analysed.size());
    }

    @Test
    void aFailedEventSentAgainUnderANewDeliveryIdIsRetriedOnTheSameRun() {
        WebhookResult first = send("d1", B);
        store.fail(first.runId(), "git exploded");

        WebhookResult retry = send("d2", B);

        assertEquals(Outcome.ACCEPTED, retry.outcome());
        assertEquals(first.runId(), retry.runId(), "same run, not a new one");
        assertEquals(List.of(first.runId(), first.runId()), analysed);
        assertEquals(RunStatus.PENDING, store.find(first.runId()).orElseThrow().status());
        assertEquals(1, store.recent(null, 10).size());
    }

    @Test
    void anInterruptedEventSentAgainIsRetriedOnTheSameRun() {
        WebhookResult first = send("d1", B);
        store.markRunning(first.runId());
        store.interruptRunningBefore(java.time.Instant.now().plusSeconds(60), "INTERRUPTED: restart");

        WebhookResult retry = send("d2", B);

        assertEquals(Outcome.ACCEPTED, retry.outcome());
        assertEquals(first.runId(), retry.runId());
        assertEquals(2, analysed.size());
    }

    @Test
    void aCancelledEventIsNotRestartedByAnotherDelivery() {
        WebhookResult first = send("d1", B);
        assertTrue(store.cancel(first.runId(), "not wanted"));

        WebhookResult again = send("d2", B);

        assertEquals(Outcome.DUPLICATE, again.outcome());
        assertEquals(1, analysed.size(), "an operator's cancellation is not undone by a redelivery");
        assertEquals(RunStatus.CANCELLED, store.find(first.runId()).orElseThrow().status());
    }

    @Test
    void manyDeliveriesAtTheSameMomentAnalyseTheEventOnce() throws Exception {
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<WebhookResult>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                String delivery = "burst-" + i;
                results.add(pool.submit(() -> {
                    go.await();
                    return send(delivery, B);
                }));
            }
            go.countDown();
            int accepted = 0;
            for (Future<WebhookResult> r : results) {
                if (r.get(30, TimeUnit.SECONDS).outcome() == Outcome.ACCEPTED) {
                    accepted++;
                }
            }
            assertEquals(1, accepted);
            assertEquals(1, analysed.size());
            assertEquals(1, store.recent(null, 10).size());
        } finally {
            pool.shutdownNow();
        }
    }

    // ---------------------------------------------------------------- a worker that arrives after someone else

    private static WebhookEvent event(String delivery) {
        return new WebhookEvent(WebhookEvent.Kind.PULL_REQUEST, "acme/shop", "feature", A, B, 3, "synchronize", delivery);
    }

    @Test
    void aWorkerThatStartsAfterACancellationChangesNothingAndReportsNoFailure() {
        long id = store.accept(RunRequest.from(event("d1"))).runId();
        assertTrue(store.cancel(id, "not wanted"));

        new ImpactJob(null, store).run(id, event("d1"));

        assertEquals(RunStatus.CANCELLED, store.find(id).orElseThrow().status());
        assertEquals("CANCELLED: not wanted", store.find(id).orElseThrow().error());
        List<WorkflowEvent> events = history.forRun(WorkflowKind.ANALYSIS, id);
        assertEquals(2, events.size(), "only the creation and the cancellation");
        assertFalse(events.stream().anyMatch(e -> "FAILED".equals(e.toStatus())));
    }

    @Test
    void aWorkerThatFindsTheRunAlreadyFinishedDoesNotOverwriteIt() {
        long id = store.accept(RunRequest.from(event("d1"))).runId();
        store.complete(id, new CommitImpact(new com.repoimpact.git.ChangeSet(List.of(), List.of(), List.of(), List.of()), List.of()));

        new ImpactJob(null, store).run(id, event("d1")); // a duplicate dispatch

        assertEquals(RunStatus.COMPLETED, store.find(id).orElseThrow().status());
        assertNotNull(store.find(id).orElseThrow().finishedAt());
        assertEquals(2, history.forRun(WorkflowKind.ANALYSIS, id).size());
    }

    @Test
    void aWorkerWhoseRunWasInterruptedMeanwhileCannotCompleteItLate() {
        long id = store.accept(RunRequest.from(event("d1"))).runId();
        ImpactJob job = new ImpactJob(null, store, (repo, oldRev, newRev) -> {
            throw new IllegalStateException("never reached");
        });
        store.markRunning(id);
        store.interruptRunningBefore(java.time.Instant.now().plusSeconds(60), "INTERRUPTED: restart");

        job.run(id, event("d1")); // markRunning is refused, so the analysis is not even started

        assertEquals(RunStatus.INTERRUPTED, store.find(id).orElseThrow().status());
        assertEquals("INTERRUPTED: restart", store.find(id).orElseThrow().error());
    }
}
