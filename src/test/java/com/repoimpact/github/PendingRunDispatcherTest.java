package com.repoimpact.github;

import com.repoimpact.github.WebhookResult.Outcome;
import com.repoimpact.impact.CommitImpact;
import com.repoimpact.git.ChangeSet;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemorySourceStore;
import com.repoimpact.store.RunRecord;
import com.repoimpact.store.RunRequest;
import com.repoimpact.store.RunStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

import static com.repoimpact.github.SourcePayloads.forkPr;
import static com.repoimpact.github.WebhookPayloadParserTest.A;
import static com.repoimpact.github.WebhookPayloadParserTest.B;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Webhooks that were accepted but never analysed (the process died in between) are not lost. */
class PendingRunDispatcherTest {

    private static final Instant T0 = Instant.parse("2026-01-01T10:00:00Z");
    private static final Instant BOOT = Instant.parse("2026-01-01T10:05:00Z");

    @TempDir
    Path tmp;

    private Instant now = T0;
    private final Clock clock = new Clock() {
        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    };
    private final InMemoryAnalysisStore store = new InMemoryAnalysisStore(clock);
    private final List<WebhookEvent> started = new ArrayList<>();
    private final List<Long> startedIds = new ArrayList<>();
    private final ImpactJob recordingJob = new ImpactJob(null, null) {
        @Override
        public void run(long runId, WebhookEvent event) {
            startedIds.add(runId);
            started.add(event);
        }
    };

    private long accept(String delivery, WebhookEvent.Kind kind, Integer pr, String base, Instant at) {
        now = at;
        return store.accept(RunRequest.from(new WebhookEvent(kind, "acme/shop", "feature", base, B, pr,
                kind == WebhookEvent.Kind.PULL_REQUEST ? "opened" : null, delivery))).runId();
    }

    private PendingRunDispatcher dispatcher(Executor executor) {
        return new PendingRunDispatcher(store, recordingJob, executor, BOOT);
    }

    @Test
    void anOrphanedPullRequestRunIsHandedToTheWorkersWithItsEventRebuilt() {
        long id = accept("d1", WebhookEvent.Kind.PULL_REQUEST, 3, A, T0);
        assertEquals(1, dispatcher(Runnable::run).dispatchOrphans());
        assertEquals(List.of(id), startedIds);
        WebhookEvent e = started.get(0);
        assertEquals(WebhookEvent.Kind.PULL_REQUEST, e.kind());
        assertEquals("acme/shop", e.repository());
        assertEquals("feature", e.branch());
        assertEquals(A, e.baseSha());
        assertEquals(B, e.headSha());
        assertEquals(Integer.valueOf(3), e.prNumber());
        assertEquals("d1", e.deliveryId());
        assertNull(e.action());
    }

    @Test
    void aPushThatCreatedABranchKeepsItsMissingBase() {
        accept("d1", WebhookEvent.Kind.PUSH, null, null, T0);
        dispatcher(Runnable::run).dispatchOrphans();
        assertNull(started.get(0).baseSha());
        assertNull(started.get(0).prNumber());
    }

    @Test
    void runsOfTheCurrentProcessAreLeftAlone() {
        accept("d1", WebhookEvent.Kind.PULL_REQUEST, 3, A, BOOT);
        accept("d2", WebhookEvent.Kind.PULL_REQUEST, 4, A, BOOT.plusSeconds(30));
        assertEquals(0, dispatcher(Runnable::run).dispatchOrphans());
        assertTrue(started.isEmpty());
    }

    @Test
    void onlyPendingRunsAreDispatched() {
        long running = accept("d1", WebhookEvent.Kind.PULL_REQUEST, 3, A, T0);
        long done = accept("d2", WebhookEvent.Kind.PULL_REQUEST, 4, A, T0);
        long failed = accept("d3", WebhookEvent.Kind.PULL_REQUEST, 5, A, T0);
        long pending = accept("d4", WebhookEvent.Kind.PULL_REQUEST, 6, A, T0);
        store.markRunning(running);
        store.markRunning(done);
        store.complete(done, new CommitImpact(new ChangeSet(List.of(), List.of(), List.of(), List.of()), List.of()));
        store.fail(failed, "boom");
        dispatcher(Runnable::run).dispatchOrphans();
        assertEquals(List.of(pending), startedIds);
        assertEquals(RunStatus.RUNNING, store.find(running).orElseThrow().status(), "a run interrupted while RUNNING is 7.4b's job");
        assertEquals(RunStatus.FAILED, store.find(failed).orElseThrow().status());
    }

    @Test
    void theOldestRunsAreStartedFirst() {
        long first = accept("d1", WebhookEvent.Kind.PULL_REQUEST, 3, A, T0);
        long second = accept("d2", WebhookEvent.Kind.PULL_REQUEST, 4, A, T0.plusSeconds(5));
        dispatcher(Runnable::run).dispatchOrphans();
        assertEquals(List.of(first, second), startedIds);
    }

    @Test
    void whenTheQueueFillsUpTheRestAreMarkedFailedSoARedeliveryCanRetryThem() {
        long a = accept("d1", WebhookEvent.Kind.PULL_REQUEST, 3, A, T0);
        long b = accept("d2", WebhookEvent.Kind.PULL_REQUEST, 4, A, T0.plusSeconds(1));
        long c = accept("d3", WebhookEvent.Kind.PULL_REQUEST, 5, A, T0.plusSeconds(2));
        AtomicInteger room = new AtomicInteger(1);
        Executor limited = task -> {
            if (room.getAndDecrement() <= 0) {
                throw new RejectedExecutionException("full");
            }
            task.run();
        };
        assertEquals(1, dispatcher(limited).dispatchOrphans());
        assertEquals(List.of(a), startedIds);
        for (long id : new long[] {b, c}) {
            RunRecord r = store.find(id).orElseThrow();
            assertEquals(RunStatus.FAILED, r.status());
            assertEquals(PendingRunDispatcher.QUEUE_FULL_MESSAGE, r.error());
            assertTrue(store.requeue(id), "a redelivery can put it back in the queue");
        }
    }

    @Test
    void nothingPendingMeansNothingHappens() {
        Executor mustNotBeUsed = task -> {
            throw new AssertionError("executor used");
        };
        assertEquals(0, dispatcher(mustNotBeUsed).dispatchOrphans());
    }

    // ------------------------------------------------------------------ the whole crash scenario

    @Test
    void aCrashBetweenAcceptanceAndDispatchDoesNotLoseTheWebhook() {
        now = T0;
        InMemorySourceStore sources = new InMemorySourceStore();
        List<Runnable> lostWithTheProcess = new ArrayList<>();
        WebhookService before = new WebhookService("s3cret", Set.of(), store, recordingJob, lostWithTheProcess::add, sources);
        byte[] body = forkPr("opened", 3).getBytes(StandardCharsets.UTF_8);
        WebhookResult accepted = before.handle("pull_request", "d1", WebhookSignature.sign("s3cret", body), body);
        assertEquals(Outcome.ACCEPTED, accepted.outcome());
        long id = accepted.runId();
        // ... the process dies here: the queued task is gone, the database rows stay
        assertEquals(RunStatus.PENDING, store.find(id).orElseThrow().status());
        assertTrue(sources.find("d1").isPresent(), "the source was stored before the run was accepted");

        // a redelivery while nothing is alive to process it is only a duplicate
        assertEquals(Outcome.DUPLICATE, before.handle("pull_request", "d1", WebhookSignature.sign("s3cret", body), body).outcome());

        // restart: a new process dispatches what the old one accepted
        AtomicInteger analyses = new AtomicInteger();
        RepositoryManager repositories = new RepositoryManager(tmp, "https://github.com", "") {
            @Override
            public Prepared prepare(WebhookEvent event) {
                return new Prepared(tmp, event.baseSha(), event.baseSha(), event.headSha());
            }
        };
        ImpactJob realJob = new ImpactJob(repositories, store, (repo, oldRev, newRev) -> {
            analyses.incrementAndGet();
            return new CommitImpact(new ChangeSet(List.of(), List.of(), List.of(), List.of()), List.of());
        });
        now = BOOT.plusSeconds(1);
        assertEquals(1, new PendingRunDispatcher(store, realJob, Runnable::run, BOOT).dispatchOrphans());
        RunRecord run = store.find(id).orElseThrow();
        assertEquals(RunStatus.COMPLETED, run.status());
        assertEquals(1, analyses.get(), "analysed exactly once");
        assertEquals(B, run.headSha());
        assertTrue(sources.find("d1").orElseThrow().known(), "the source survived for the execution decision");
        assertTrue(lostWithTheProcess.size() == 1);
    }
<<<<<<< HEAD

    @Test
    void stalePendingRunsAreHandedOverAgainOnlyWhenIdleAndNeverFailed() {
        long old = accept("stale-1", WebhookEvent.Kind.PUSH, null, A, T0);
        long young = accept("young-1", WebhookEvent.Kind.PUSH, null, A, T0.plusSeconds(500));
        PendingRunDispatcher d = dispatcher(Runnable::run);
        Instant cutoff = T0.plusSeconds(100);

        assertEquals(0, d.redispatchStale(cutoff, () -> false), "a busy queue is left alone");
        assertTrue(startedIds.isEmpty());

        assertEquals(1, d.redispatchStale(cutoff, () -> true));
        assertEquals(List.of(old), startedIds);
        assertEquals(RunStatus.PENDING, store.find(old).orElseThrow().status());
        assertEquals(RunStatus.PENDING, store.find(young).orElseThrow().status());
    }

    @Test
    void aFullQueueDuringAStaleRedispatchLeavesTheRunsPendingNotFailed() {
        long id = accept("stale-2", WebhookEvent.Kind.PUSH, null, A, T0);
        PendingRunDispatcher d = dispatcher(r -> {
            throw new RejectedExecutionException("full");
        });

        assertEquals(0, d.redispatchStale(T0.plusSeconds(100), () -> true));
        assertEquals(RunStatus.PENDING, store.find(id).orElseThrow().status());
    }
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
}
