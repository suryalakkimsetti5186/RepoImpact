package com.repoimpact.store;

import com.repoimpact.github.WebhookEvent;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Phase 7.5a: {@link AnalysisStore#acceptEvent}, the logical idempotency of a webhook event, for every implementation. */
final class EventContract {

    record Env(AnalysisStore analyses, WorkflowHistory history) {
    }

    private EventContract() {
    }

    private static RunRequest pr(String delivery, String repo, int number, String head) {
        return new RunRequest(delivery, WebhookEvent.Kind.PULL_REQUEST, repo, "feature", number, "a".repeat(40), head);
    }

    private static RunRequest push(String delivery, String repo, String branch, String head) {
        return new RunRequest(delivery, WebhookEvent.Kind.PUSH, repo, branch, null, null, head);
    }

    static void theSameEventUnderAnotherDeliveryIdReturnsTheExistingRun(Function<Clock, Env> f) {
        Env e = f.apply(Clock.systemUTC());
        AcceptResult first = e.analyses().acceptEvent(pr("d1", "acme/shop", 7, "b".repeat(40)));
        AcceptResult second = e.analyses().acceptEvent(pr("d2", "acme/shop", 7, "b".repeat(40)));

        assertTrue(first.created());
        assertFalse(first.sameEvent());
        assertFalse(second.created());
        assertTrue(second.sameEvent(), "found by the event, not by the delivery id");
        assertEquals(first.runId(), second.runId());
        assertEquals(RunStatus.PENDING, second.status());
        assertEquals(1, e.analyses().recent(null, 10).size(), "one analysis, not two");
    }

    static void theSameDeliveryIdStillReturnsItsRunWithoutTheEventFlag(Function<Clock, Env> f) {
        Env e = f.apply(Clock.systemUTC());
        AcceptResult first = e.analyses().acceptEvent(pr("d1", "acme/shop", 7, "b".repeat(40)));
        AcceptResult again = e.analyses().acceptEvent(pr("d1", "acme/shop", 7, "b".repeat(40)));
        assertFalse(again.created());
        assertFalse(again.sameEvent(), "a redelivery of the same delivery id is found by the delivery id");
        assertEquals(first.runId(), again.runId());
    }

    static void aDifferentCommitPullRequestOrRepositoryIsANewEvent(Function<Clock, Env> f) {
        Env e = f.apply(Clock.systemUTC());
        long base = e.analyses().acceptEvent(pr("d1", "acme/shop", 7, "b".repeat(40))).runId();
        AcceptResult otherHead = e.analyses().acceptEvent(pr("d2", "acme/shop", 7, "c".repeat(40)));
        AcceptResult otherPr = e.analyses().acceptEvent(pr("d3", "acme/shop", 8, "b".repeat(40)));
        AcceptResult otherRepo = e.analyses().acceptEvent(pr("d4", "acme/other", 7, "b".repeat(40)));

        for (AcceptResult r : List.of(otherHead, otherPr, otherRepo)) {
            assertTrue(r.created());
            assertFalse(r.sameEvent());
            assertNotEquals(base, r.runId());
        }
        assertEquals(4, e.analyses().recent(null, 10).size());
    }

    static void pushesAreIdentifiedByBranchAndHeadAndNeverMatchPullRequests(Function<Clock, Env> f) {
        Env e = f.apply(Clock.systemUTC());
        String head = "d".repeat(40);
        long first = e.analyses().acceptEvent(push("p1", "acme/shop", "main", head)).runId();
        AcceptResult same = e.analyses().acceptEvent(push("p2", "acme/shop", "main", head));
        AcceptResult otherBranch = e.analyses().acceptEvent(push("p3", "acme/shop", "release", head));
        AcceptResult asPullRequest = e.analyses().acceptEvent(pr("p4", "acme/shop", 7, head));

        assertEquals(first, same.runId());
        assertTrue(same.sameEvent());
        assertTrue(otherBranch.created(), "the same commit on another branch is another event");
        assertTrue(asPullRequest.created(), "a pull request event is not a push event");
    }

    static void repositoryAndCommitCaseDoNotCreateASecondEvent(Function<Clock, Env> f) {
        Env e = f.apply(Clock.systemUTC());
        long first = e.analyses().acceptEvent(pr("d1", "Acme/Shop", 7, "ABCDEF" + "0".repeat(34))).runId();
        AcceptResult second = e.analyses().acceptEvent(pr("d2", "acme/shop", 7, "abcdef" + "0".repeat(34)));
        assertEquals(first, second.runId());
        assertTrue(second.sameEvent());
    }

    static void plainAcceptKeepsItsOldBehaviourAndWritesNoEventKey(Function<Clock, Env> f) {
        Env e = f.apply(Clock.systemUTC());
        long a = e.analyses().accept(pr("d1", "acme/shop", 7, "b".repeat(40))).runId();
        AcceptResult b = e.analyses().accept(pr("d2", "acme/shop", 7, "b".repeat(40)));
        assertTrue(b.created(), "accept still identifies a run by its delivery id only");
        assertNotEquals(a, b.runId());

        AcceptResult viaEvent = e.analyses().acceptEvent(pr("d3", "acme/shop", 7, "b".repeat(40)));
        assertTrue(viaEvent.created(), "runs created before event keys existed are not matched");
        assertFalse(viaEvent.sameEvent());
    }

    static void aFailedOrInterruptedDuplicateShowsItsStatusSoTheCallerCanRetry(Function<Clock, Env> f) {
        Env e = f.apply(Clock.systemUTC());
        long id = e.analyses().acceptEvent(pr("d1", "acme/shop", 7, "b".repeat(40))).runId();
        e.analyses().fail(id, "git exploded");

        AcceptResult dup = e.analyses().acceptEvent(pr("d2", "acme/shop", 7, "b".repeat(40)));
        assertFalse(dup.created());
        assertEquals(RunStatus.FAILED, dup.status());
        assertTrue(e.analyses().requeue(dup.runId()));
        assertEquals(RunStatus.PENDING, e.analyses().find(id).orElseThrow().status());
        assertEquals(1, e.analyses().recent(null, 10).size(), "still one analysis");
    }

    static void aCancelledEventIsNotRestartedByAnotherDelivery(Function<Clock, Env> f) {
        Env e = f.apply(Clock.systemUTC());
        long id = e.analyses().acceptEvent(pr("d1", "acme/shop", 7, "b".repeat(40))).runId();
        assertTrue(e.analyses().cancel(id, "not wanted"));

        AcceptResult dup = e.analyses().acceptEvent(pr("d2", "acme/shop", 7, "b".repeat(40)));
        assertFalse(dup.created());
        assertEquals(RunStatus.CANCELLED, dup.status());
        assertFalse(e.analyses().requeue(dup.runId()), "an operator's cancellation is respected");
        assertEquals(RunStatus.CANCELLED, e.analyses().find(id).orElseThrow().status());
    }

    static void aDuplicateAddsNothingToTheHistory(Function<Clock, Env> f) {
        Env e = f.apply(Clock.systemUTC());
        long id = e.analyses().acceptEvent(pr("d1", "acme/shop", 7, "b".repeat(40))).runId();
        e.analyses().acceptEvent(pr("d2", "acme/shop", 7, "b".repeat(40)));
        e.analyses().acceptEvent(pr("d3", "acme/shop", 7, "b".repeat(40)));
        assertEquals(1, e.history().forRun(WorkflowKind.ANALYSIS, id).size());
        assertEquals(1, e.history().forAnalysis(id).size());
    }

    /** Several requests for one event at the same moment: one analysis is created and everyone is told which. */
    static void simultaneousDeliveriesOfOneEventCreateExactlyOneRun(Function<Clock, Env> f) throws Exception {
        Env e = f.apply(Clock.systemUTC());
        int threads = 6;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch ready = new CountDownLatch(threads);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<AcceptResult>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                String delivery = "race-" + i;
                results.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return e.analyses().acceptEvent(pr(delivery, "acme/shop", 7, "b".repeat(40)));
                }));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            go.countDown();
            List<AcceptResult> all = new ArrayList<>();
            for (Future<AcceptResult> r : results) {
                all.add(r.get(30, TimeUnit.SECONDS));
            }
            assertEquals(1, all.stream().filter(AcceptResult::created).count(), "exactly one request created the run");
            Set<Long> ids = all.stream().map(AcceptResult::runId).collect(Collectors.toSet());
            assertEquals(1, ids.size(), "everyone got the same run");
            assertEquals(1, e.analyses().recent(null, 10).size());
            assertEquals(1, e.history().forRun(WorkflowKind.ANALYSIS, ids.iterator().next()).size());
        } finally {
            pool.shutdownNow();
        }
    }
}
