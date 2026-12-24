package com.repoimpact.github;

import com.repoimpact.git.ChangeSet;
import com.repoimpact.impact.CommitImpact;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemoryLeaseStore;
import com.repoimpact.store.InMemoryWorkflowHistory;
import com.repoimpact.store.LeaseKeys;
import com.repoimpact.store.LeaseTestKit.Hand;
import com.repoimpact.store.RunRecord;
import com.repoimpact.store.RunRequest;
import com.repoimpact.store.RunStatus;
import com.repoimpact.workflow.LeaseKeeper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The analysis worker under leases: it claims the run, stops when the lease is lost and never overwrites a recovery. */
class ImpactJobLeaseTest {

    private static final String A = "a".repeat(40);
    private static final String B = "b".repeat(40);
    private static final Duration TTL = Duration.ofSeconds(120);

    private final Hand clock = new Hand();
    private final InMemoryLeaseStore leases = new InMemoryLeaseStore(clock);
    private final InMemoryAnalysisStore store = new InMemoryAnalysisStore(clock, new InMemoryWorkflowHistory(), leases);
    private final LeaseKeeper keeper = new LeaseKeeper(leases, "node-a", TTL, Duration.ofSeconds(30));
    private final WebhookEvent event = new WebhookEvent(WebhookEvent.Kind.PULL_REQUEST, "acme/shop", "feature", A, B, 3, "opened", "d1");

    private static final CommitImpact EMPTY = new CommitImpact(new ChangeSet(List.of(), List.of(), List.of(), List.of()), List.of());

    private static RepositoryManager repositories() {
        return new RepositoryManager(Path.of("unused"), "https://github.com", "") {
            @Override
            public Prepared prepare(WebhookEvent e) {
                return new Prepared(Path.of("unused"), A, A, B);
            }
        };
    }

    private ImpactJob job(ImpactJob.Analysis analysis) {
        ImpactJob job = new ImpactJob(repositories(), store, analysis);
        job.setLeases(keeper);
        return job;
    }

    private long accepted() {
        return store.accept(RunRequest.from(event)).runId();
    }

    @Test
    void aRunIsAnalysedUnderItsLeaseAndTheLeaseIsReleasedAfterwards() {
        long id = accepted();
        AtomicBoolean heldDuringAnalysis = new AtomicBoolean();
        job((repo, o, n) -> {
            heldDuringAnalysis.set(leases.find(LeaseKeys.analysis(id)).filter(i -> !i.expired()).isPresent());
            return EMPTY;
        }).run(id, event);

        assertTrue(heldDuringAnalysis.get());
        assertEquals(RunStatus.COMPLETED, store.find(id).orElseThrow().status());
        assertTrue(leases.find(LeaseKeys.analysis(id)).isEmpty());
    }

    @Test
    void theLeaseIsAlreadyReleasedWhenTheFollowUpRuns() {
        long id = accepted();
        AtomicBoolean leaseGone = new AtomicBoolean();
        ImpactJob job = job((repo, o, n) -> EMPTY);
        job.setAfterAnalysis((runId, prepared) -> leaseGone.set(leases.find(LeaseKeys.analysis(runId)).isEmpty()));
        job.run(id, event);
        assertTrue(leaseGone.get());
    }

    @Test
    void aRunLeasedToAnotherInstanceIsSkippedAndLeftAlone() {
        long id = accepted();
        new LeaseKeeper(leases, "node-b", TTL, Duration.ofSeconds(30)).acquire(LeaseKeys.analysis(id)).orElseThrow();
        AtomicInteger analysed = new AtomicInteger();
        job((repo, o, n) -> {
            analysed.incrementAndGet();
            return EMPTY;
        }).run(id, event);

        assertEquals(0, analysed.get(), "two instances never analyse the same run");
        assertEquals(RunStatus.PENDING, store.find(id).orElseThrow().status());
    }

    @Test
    void twoInstancesHandedTheSameRunAnalyseItOnce() {
        long id = accepted();
        AtomicInteger analysed = new AtomicInteger();
        ImpactJob second = new ImpactJob(repositories(), store, (repo, o, n) -> {
            analysed.incrementAndGet();
            return EMPTY;
        });
        second.setLeases(new LeaseKeeper(leases, "node-b", TTL, Duration.ofSeconds(30)));
        // while node-a analyses, node-b is handed the same run (for example by its pending-run dispatcher)
        job((repo, o, n) -> {
            second.run(id, event);
            analysed.incrementAndGet();
            return EMPTY;
        }).run(id, event);

        assertEquals(1, analysed.get());
        assertEquals(RunStatus.COMPLETED, store.find(id).orElseThrow().status());
    }

    @Test
    void aWorkerThatLostItsLeaseToARecoveryWritesNothing() {
        long id = accepted();
        job((repo, o, n) -> {
            // this worker stalls past its lease; another instance recovers the run meanwhile
            clock.advance(Duration.ofSeconds(121));
            var recovery = new LeaseKeeper(leases, "node-b", TTL, Duration.ofSeconds(30)).acquire(LeaseKeys.analysis(id)).orElseThrow();
            store.interrupt(id, "INTERRUPTED: recovered");
            recovery.close();
            return EMPTY;
        }).run(id, event);

        RunRecord r = store.find(id).orElseThrow();
        assertEquals(RunStatus.INTERRUPTED, r.status(), "the recovery stands");
        assertEquals("INTERRUPTED: recovered", r.error());
    }

    @Test
    void aWorkerThatLearnsItLostTheLeaseThroughTheHeartbeatDoesNotComplete() {
        long id = accepted();
        job((repo, o, n) -> {
            clock.advance(Duration.ofSeconds(121));
            assertEquals(1, keeper.renewAll(), "the heartbeat finds the lease gone");
            return EMPTY;
        }).run(id, event);

        assertEquals(RunStatus.RUNNING, store.find(id).orElseThrow().status(), "left for recovery to settle");
        assertTrue(store.report(id).orElseThrow().changedMethods().isEmpty());
    }

    @Test
    void aFailedAnalysisIsRecordedUnderTheLeaseAndTheLeaseIsReleased() {
        long id = accepted();
        job((repo, o, n) -> {
            throw new IOException("bad repository");
        }).run(id, event);

        RunRecord r = store.find(id).orElseThrow();
        assertEquals(RunStatus.FAILED, r.status());
        assertTrue(r.error().contains("bad repository"));
        assertTrue(leases.find(LeaseKeys.analysis(id)).isEmpty());
    }

    @Test
    void aFailureOfAWorkerThatLostItsLeaseIsNotRecorded() {
        long id = accepted();
        job((repo, o, n) -> {
            clock.advance(Duration.ofSeconds(121));
            new LeaseKeeper(leases, "node-b", TTL, Duration.ofSeconds(30)).acquire(LeaseKeys.analysis(id)).orElseThrow();
            store.interrupt(id, "INTERRUPTED: recovered");
            throw new IOException("late failure");
        }).run(id, event);

        assertEquals(RunStatus.INTERRUPTED, store.find(id).orElseThrow().status());
        assertFalse(store.find(id).orElseThrow().error().contains("late failure"));
    }

    @Test
    void aDatabaseThatCannotBeAskedLeavesTheRunPendingInsteadOfFailingIt() {
        long id = accepted();
        com.repoimpact.store.LeaseStore down = new com.repoimpact.store.LeaseStore() {
            public java.util.Optional<com.repoimpact.store.Lease> acquire(String k, String o, Duration t) {
                throw new com.repoimpact.store.StoreException("db down", null);
            }
            public boolean renew(com.repoimpact.store.Lease l, Duration t) { return false; }
            public boolean release(com.repoimpact.store.Lease l) { return false; }
            public boolean isHeld(com.repoimpact.store.Lease l) { return false; }
            public java.util.Optional<Info> find(String k) { return java.util.Optional.empty(); }
        };
        ImpactJob job = new ImpactJob(repositories(), store, (repo, o, n) -> EMPTY);
        job.setLeases(new LeaseKeeper(down, "node-a", TTL, Duration.ofSeconds(30)));
        job.run(id, event);
        assertEquals(RunStatus.PENDING, store.find(id).orElseThrow().status());
    }

    @Test
    void withoutAKeeperTheJobBehavesAsBefore() {
        long id = accepted();
        new ImpactJob(repositories(), store, (repo, o, n) -> EMPTY).run(id, event);
        assertEquals(RunStatus.COMPLETED, store.find(id).orElseThrow().status());
        assertTrue(leases.find(LeaseKeys.analysis(id)).isEmpty());
    }
}
