package com.repoimpact.workflow;

import com.repoimpact.git.ChangeSet;
import com.repoimpact.github.WebhookEvent;
import com.repoimpact.impact.CommitImpact;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemoryTestImpactStore;
import com.repoimpact.store.RunRecord;
import com.repoimpact.store.RunRequest;
import com.repoimpact.store.RunStatus;
import com.repoimpact.store.TiaStatus;
import com.repoimpact.tia.TestImpactReport;
import com.repoimpact.tia.TestImpactSummary;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Start-up recovery with the in-memory stores; the SQL itself is covered by the store contract tests. */
class StaleRunRecoveryTest {

    private static final Instant BOOT = Instant.parse("2026-01-01T12:00:00Z");

    static final class Hand extends Clock {
        Instant now = BOOT.minusSeconds(3600);

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private final Hand clock = new Hand();
    private final InMemoryAnalysisStore analyses = new InMemoryAnalysisStore(clock);
    private final InMemoryTestImpactStore tia = new InMemoryTestImpactStore(clock);
    private final StaleRunRecovery recovery = new StaleRunRecovery(analyses, tia, BOOT);

    private long run(String delivery) {
        return analyses.accept(new RunRequest(delivery, WebhookEvent.Kind.PULL_REQUEST, "acme/shop", "f", 3,
                "a".repeat(40), "b".repeat(40))).runId();
    }

    private static CommitImpact impact() {
        return new CommitImpact(new ChangeSet(List.of(), List.of(), List.of(), List.of()), List.of());
    }

    private static TestImpactReport emptyReport() {
        return new TestImpactReport(List.of(), List.of(), List.of(),
                new TestImpactSummary(0, 0, 0, 0, 0, 0, 0, 0, Map.of(), Map.of(), 0, 0, 0), List.of());
    }

    @Test
    void runsThatWereRunningBeforeBootAreInterrupted() {
        long a = run("d1");
        analyses.markRunning(a);
        long t = run("d2");
        analyses.complete(t, impact());
        tia.markRunning(t, "b".repeat(40));
        StaleRunRecovery.Result r = recovery.recover();
        assertEquals(List.of(a), r.analyses());
        assertEquals(List.of(t), r.testImpact());
        assertEquals(2, r.total());
        RunRecord rec = analyses.find(a).orElseThrow();
        assertEquals(RunStatus.INTERRUPTED, rec.status());
        assertTrue(rec.error().startsWith("INTERRUPTED"));
        assertEquals(TiaStatus.INTERRUPTED, tia.findRun(t).orElseThrow().status());
    }

    @Test
    void runsStartedAfterBootBelongToThisProcessAndAreLeftAlone() {
        clock.now = BOOT.plusSeconds(5);
        long a = run("d1");
        analyses.markRunning(a);
        tia.markRunning(a, "b".repeat(40));
        assertEquals(0, recovery.recover().total());
        assertEquals(RunStatus.RUNNING, analyses.find(a).orElseThrow().status());
        assertEquals(TiaStatus.RUNNING, tia.findRun(a).orElseThrow().status());
    }

    @Test
    void finishedAndWaitingRunsAreNotInterruptedAndNothingIsRerun() {
        long pending = run("p");
        long done = run("c");
        analyses.markRunning(done);
        analyses.complete(done, impact());
        tia.complete(done, "b".repeat(40), emptyReport());
        long failed = run("f");
        analyses.markRunning(failed);
        analyses.fail(failed, "boom");
        assertEquals(0, recovery.recover().total());
        assertEquals(RunStatus.PENDING, analyses.find(pending).orElseThrow().status());
        assertEquals(RunStatus.COMPLETED, analyses.find(done).orElseThrow().status());
        assertEquals(RunStatus.FAILED, analyses.find(failed).orElseThrow().status());
        assertEquals(TiaStatus.COMPLETED, tia.findRun(done).orElseThrow().status());
    }

    @Test
    void recoveryIsRepeatable() {
        long a = run("d1");
        analyses.markRunning(a);
        assertEquals(1, recovery.recover().total());
        assertEquals(0, recovery.recover().total());
    }

    @Test
    void anInterruptedAnalysisIsPickedUpAgainByARedeliveryNotByRecovery() {
        long a = run("d1");
        analyses.markRunning(a);
        recovery.recover();
        assertEquals(RunStatus.INTERRUPTED, analyses.find(a).orElseThrow().status());
        assertTrue(analyses.requeue(a));
        assertEquals(RunStatus.PENDING, analyses.find(a).orElseThrow().status());
    }
}
