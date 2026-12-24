package com.repoimpact.github;

import com.repoimpact.github.WebhookResult.Outcome;
import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.RunStatus;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import static com.repoimpact.github.WebhookPayloadParserTest.A;
import static com.repoimpact.github.WebhookPayloadParserTest.B;
import static com.repoimpact.github.WebhookPayloadParserTest.pullRequest;
import static com.repoimpact.github.WebhookPayloadParserTest.push;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Signature checking, event filtering and duplicate deliveries, with the analysis itself replaced by a recorder. */
class WebhookServiceTest {

    private static final String SECRET = "s3cret";

    private final AnalysisStore store = new InMemoryAnalysisStore();
    private final List<WebhookEvent> analysed = new ArrayList<>();
    private final ImpactJob job = new ImpactJob(null, null) {
        @Override
        public void run(long runId, WebhookEvent event) {
            analysed.add(event);
        }
    };

    private WebhookService service() {
        return new WebhookService(SECRET, Set.of(), store, job, Runnable::run);
    }

    private static byte[] bytes(String json) {
        return json.getBytes(StandardCharsets.UTF_8);
    }

    private static String sign(String json) {
        return WebhookSignature.sign(SECRET, bytes(json));
    }

    private WebhookResult send(WebhookService s, String event, String delivery, String json) {
        return s.handle(event, delivery, sign(json), bytes(json));
    }

    @Test
    void pushIsAcceptedAndAnalysed() {
        WebhookResult r = send(service(), "push", "d1", push("refs/heads/main", A, B, false));
        assertEquals(Outcome.ACCEPTED, r.outcome());
        assertNotNull(r.runId());
        assertEquals(1, analysed.size());
        assertEquals(WebhookEvent.Kind.PUSH, analysed.get(0).kind());
        assertEquals(B, analysed.get(0).headSha());
        assertEquals("d1", analysed.get(0).deliveryId());
    }

    @Test
    void pullRequestIsAcceptedAndAnalysed() {
        int n = 0;
        for (String action : new String[] {"opened", "synchronize", "reopened"}) {
            analysed.clear();
            // Phase 7.5a: the same pull request and head commit is one event, so each action carries its own commit.
            String head = "b".repeat(39) + (n++);
            WebhookResult r = send(service(), "pull_request", "pr-" + action, pullRequest(action, 3, A, head));
            assertEquals(Outcome.ACCEPTED, r.outcome(), action);
            assertEquals(1, analysed.size(), action);
            assertEquals(Integer.valueOf(3), analysed.get(0).prNumber(), action);
        }
    }

    @Test
    void badSignatureIsRefusedBeforeAnythingElse() {
        String body = push("refs/heads/main", A, B, false);
        WebhookResult wrong = service().handle("push", "d1", WebhookSignature.sign("other", bytes(body)), bytes(body));
        WebhookResult missing = service().handle("push", "d2", null, bytes(body));
        WebhookResult tampered = service().handle("push", "d3", sign(body), bytes(body.replace("main", "evil")));
        assertEquals(Outcome.UNAUTHORIZED, wrong.outcome());
        assertEquals(Outcome.UNAUTHORIZED, missing.outcome());
        assertEquals(Outcome.UNAUTHORIZED, tampered.outcome());
        assertTrue(analysed.isEmpty());
        assertTrue(store.recent(null, 10).isEmpty(), "an unauthenticated request must leave no trace");
    }

    @Test
    void unsignedGarbageIsUnauthorizedNotBadRequest() {
        WebhookResult r = service().handle("push", "d1", null, bytes("not json"));
        assertEquals(Outcome.UNAUTHORIZED, r.outcome());
    }

    @Test
    void withoutASecretNothingIsAccepted() {
        String body = push("refs/heads/main", A, B, false);
        WebhookService open = new WebhookService("", Set.of(), store, job, Runnable::run);
        assertEquals(Outcome.NOT_CONFIGURED, open.handle("push", "d1", sign(body), bytes(body)).outcome());
        assertTrue(analysed.isEmpty());
    }

    @Test
    void pingAndUnsupportedEventsAreAcknowledgedWithoutAnalysis() {
        assertEquals(Outcome.IGNORED, send(service(), "ping", "d1", "{\"zen\":\"x\"}").outcome());
        assertEquals(Outcome.IGNORED, send(service(), "issues", "d2", "{}").outcome());
        assertTrue(analysed.isEmpty());
        assertTrue(store.recent(null, 10).isEmpty());
    }

    @Test
    void eventsThatDoNotChangeCodeAreIgnored() {
        assertEquals(Outcome.IGNORED, send(service(), "pull_request", "d1", pullRequest("closed", 3, A, B)).outcome());
        assertEquals(Outcome.IGNORED, send(service(), "pull_request", "d2", pullRequest("labeled", 3, A, B)).outcome());
        assertEquals(Outcome.IGNORED, send(service(), "push", "d3", push("refs/heads/old", A, "0".repeat(40), true)).outcome());
        assertEquals(Outcome.IGNORED, send(service(), "push", "d4", push("refs/tags/v1", A, B, false)).outcome());
        assertTrue(analysed.isEmpty());
        assertTrue(store.recent(null, 10).isEmpty());
    }

    @Test
    void malformedAndIncompleteRequestsAreBadRequests() {
        assertEquals(Outcome.BAD_REQUEST, send(service(), "push", "d1", "{not json").outcome());
        assertEquals(Outcome.BAD_REQUEST, send(service(), "push", null, push("refs/heads/main", A, B, false)).outcome());
        assertEquals(Outcome.BAD_REQUEST, send(service(), "push", " ", push("refs/heads/main", A, B, false)).outcome());
        assertEquals(Outcome.BAD_REQUEST, send(service(), null, "d2", "{}").outcome());
        assertEquals(Outcome.BAD_REQUEST, send(service(), "push", "d3", "{}").outcome());
        assertTrue(analysed.isEmpty());
    }

    @Test
    void theSameDeliveryTwiceIsAnalysedOnce() {
        WebhookService s = service();
        String body = pullRequest("opened", 3, A, B);
        WebhookResult first = send(s, "pull_request", "same-delivery", body);
        WebhookResult second = send(s, "pull_request", "same-delivery", body);
        WebhookResult third = send(s, "pull_request", "same-delivery", body);

        assertEquals(Outcome.ACCEPTED, first.outcome());
        assertEquals(Outcome.DUPLICATE, second.outcome());
        assertEquals(Outcome.DUPLICATE, third.outcome());
        assertEquals(first.runId(), second.runId());
        assertEquals(1, analysed.size());
        assertEquals(1, store.recent(null, 10).size());
    }

    @Test
    void differentDeliveriesForDifferentCommitsAreSeparateRuns() {
        // Before Phase 7.5a this test sent the same commits twice and expected two runs. The same pull request and head
        // commit is now one logical event (see theSameEventUnderAnotherDeliveryIdIsNotAnalysedTwice), so the second
        // delivery here names a different head commit.
        WebhookService s = service();
        WebhookResult first = send(s, "pull_request", "delivery-1", pullRequest("synchronize", 3, A, B));
        WebhookResult second = send(s, "pull_request", "delivery-2", pullRequest("synchronize", 3, A, "c".repeat(40)));
        assertEquals(Outcome.ACCEPTED, second.outcome());
        assertNotEquals(first.runId(), second.runId());
        assertEquals(2, analysed.size());
    }

    @Test
    void theSameEventUnderAnotherDeliveryIdIsNotAnalysedTwice() {
        WebhookService s = service();
        String body = pullRequest("synchronize", 3, A, B);
        WebhookResult first = send(s, "pull_request", "delivery-1", body);
        WebhookResult second = send(s, "pull_request", "delivery-2", body);
        assertEquals(Outcome.DUPLICATE, second.outcome());
        assertEquals(first.runId(), second.runId());
        assertEquals(1, analysed.size());
        assertTrue(second.message().contains("event"), second.message());
    }

    @Test
    void redeliveryOfAFailedRunRetriesIt() {
        WebhookService s = service();
        String body = push("refs/heads/main", A, B, false);
        WebhookResult first = send(s, "push", "flaky", body);
        store.fail(first.runId(), "git exploded");

        WebhookResult retry = send(s, "push", "flaky", body);

        assertEquals(Outcome.ACCEPTED, retry.outcome());
        assertEquals(first.runId(), retry.runId(), "same run, not a new one");
        assertEquals(2, analysed.size());
        assertEquals(RunStatus.PENDING, store.find(first.runId()).orElseThrow().status());
        assertNull(store.find(first.runId()).orElseThrow().error());
    }

    @Test
    void redeliveryWhileRunningOrCompletedDoesNotRetry() {
        WebhookService s = service();
        String body = push("refs/heads/main", A, B, false);
        long id = send(s, "push", "d1", body).runId();
        store.markRunning(id);
        assertEquals(Outcome.DUPLICATE, send(s, "push", "d1", body).outcome());
        assertEquals(1, analysed.size());
    }

    @Test
    void aFullQueueAnswersBusyAndMarksTheRunFailedSoARedeliveryCanRetry() {
        Executor full = r -> {
            throw new RejectedExecutionException("full");
        };
        WebhookService s = new WebhookService(SECRET, Set.of(), store, job, full);
        String body = push("refs/heads/main", A, B, false);

        WebhookResult r = send(s, "push", "d1", body);

        assertEquals(Outcome.BUSY, r.outcome());
        assertEquals(RunStatus.FAILED, store.find(r.runId()).orElseThrow().status());
        WebhookResult again = send(service(), "push", "d1", body);
        assertEquals(Outcome.ACCEPTED, again.outcome());
    }

    @Test
    void onlyEnabledRepositoriesAreAnalysedWhenAListIsConfigured() {
        WebhookService s = new WebhookService(SECRET, Set.of("acme/other"), store, job, Runnable::run);
        assertEquals(Outcome.IGNORED, send(s, "push", "d1", push("refs/heads/main", A, B, false)).outcome());
        WebhookService t = new WebhookService(SECRET, Set.of("acme/shop"), store, job, Runnable::run);
        assertEquals(Outcome.ACCEPTED, send(t, "push", "d2", push("refs/heads/main", A, B, false)).outcome());
    }

    @Test
    void simultaneousDeliveriesOfTheSameIdCreateOneRun() throws Exception {
        WebhookService s = new WebhookService(SECRET, Set.of(), store, job, Runnable::run);
        String body = push("refs/heads/main", A, B, false);
        int threads = 8;
        java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        List<Thread> workers = new ArrayList<>();
        List<Outcome> outcomes = java.util.Collections.synchronizedList(new ArrayList<>());
        for (int i = 0; i < threads; i++) {
            Thread t = new Thread(() -> {
                try {
                    go.await();
                } catch (InterruptedException e) {
                    return;
                }
                outcomes.add(send(s, "push", "race", body).outcome());
            });
            workers.add(t);
            t.start();
        }
        go.countDown();
        for (Thread t : workers) {
            t.join();
        }
        assertEquals(1, outcomes.stream().filter(o -> o == Outcome.ACCEPTED).count());
        assertEquals(threads - 1, outcomes.stream().filter(o -> o == Outcome.DUPLICATE).count());
        assertEquals(1, store.recent(null, 10).size());
    }
}
