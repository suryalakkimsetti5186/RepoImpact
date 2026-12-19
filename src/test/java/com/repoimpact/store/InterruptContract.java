package com.repoimpact.store;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.function.Function;

import static com.repoimpact.store.PendingRunsContract.Hand;
import static com.repoimpact.store.PendingRunsContract.T0;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@code interruptRunningBefore} of {@link AnalysisStore} and {@link TestImpactStore} for every implementation. */
final class InterruptContract {

    record Stores(AnalysisStore analyses, TestImpactStore testImpact) {
    }

    private static final String MSG = "INTERRUPTED: test";

    private InterruptContract() {
    }

    private static long running(Stores s, Hand clock, String delivery, Instant at) {
        clock.now = at;
        long id = s.analyses().accept(StoreContract.pullRequest(delivery)).runId();
        s.analyses().markRunning(id);
        return id;
    }

    static void staleRunningAnalysesBecomeInterruptedAndFreshOnesDoNot(Function<Clock, Stores> factory) {
        Hand clock = new Hand();
        Stores s = factory.apply(clock);
        long stale = running(s, clock, "d1", T0);
        long fresh = running(s, clock, "d2", T0.plusSeconds(600));
        clock.now = T0.plusSeconds(900);
        List<Long> changed = s.analyses().interruptRunningBefore(T0.plusSeconds(300), MSG);
        assertEquals(List.of(stale), changed);
        RunRecord r = s.analyses().find(stale).orElseThrow();
        assertEquals(RunStatus.INTERRUPTED, r.status());
        assertEquals(MSG, r.error());
        assertNotNull(r.finishedAt());
        assertEquals(RunStatus.RUNNING, s.analyses().find(fresh).orElseThrow().status());
    }

    static void onlyRunningAnalysesAreTouched(Function<Clock, Stores> factory) {
        Hand clock = new Hand();
        Stores s = factory.apply(clock);
        long pending = s.analyses().accept(StoreContract.pullRequest("p")).runId();
        long done = running(s, clock, "c", T0);
        s.analyses().complete(done, StoreContract.sampleImpact());
        long failed = running(s, clock, "f", T0);
        s.analyses().fail(failed, "boom");
        long stuck = running(s, clock, "i", T0);
        s.analyses().interruptRunningBefore(T0.plusSeconds(1), MSG);
        assertEquals(RunStatus.PENDING, s.analyses().find(pending).orElseThrow().status());
        assertEquals(RunStatus.COMPLETED, s.analyses().find(done).orElseThrow().status());
        assertEquals(RunStatus.FAILED, s.analyses().find(failed).orElseThrow().status());
        assertEquals("boom", s.analyses().find(failed).orElseThrow().error());
        assertEquals(RunStatus.INTERRUPTED, s.analyses().find(stuck).orElseThrow().status());
    }

    static void interruptingTwiceChangesNothingTheSecondTime(Function<Clock, Stores> factory) {
        Hand clock = new Hand();
        Stores s = factory.apply(clock);
        running(s, clock, "d1", T0);
        assertEquals(1, s.analyses().interruptRunningBefore(T0.plusSeconds(1), MSG).size());
        assertTrue(s.analyses().interruptRunningBefore(T0.plusSeconds(1), MSG).isEmpty());
    }

    static void anInterruptedAnalysisIsRetriedByRequeueAndRedeliveryShowsItsStatus(Function<Clock, Stores> factory) {
        Hand clock = new Hand();
        Stores s = factory.apply(clock);
        long id = running(s, clock, "d1", T0);
        s.analyses().interruptRunningBefore(T0.plusSeconds(1), MSG);
        AcceptResult again = s.analyses().accept(StoreContract.pullRequest("d1"));
        assertFalse(again.created());
        assertEquals(RunStatus.INTERRUPTED, again.status());
        assertTrue(s.analyses().requeue(id));
        RunRecord r = s.analyses().find(id).orElseThrow();
        assertEquals(RunStatus.PENDING, r.status());
        assertEquals(null, r.error());
        assertFalse(s.analyses().requeue(id), "a pending run is not requeued again");
    }

    static void staleTestImpactRunsBecomeInterruptedAndKeepEarlierResults(Function<Clock, Stores> factory) {
        Hand clock = new Hand();
        Stores s = factory.apply(clock);
        long a = running(s, clock, "d1", T0);
        s.analyses().complete(a, StoreContract.sampleImpact());
        clock.now = T0;
        s.testImpact().complete(a, TiaStoreContract.HEAD, TiaStoreContract.sample(1));
        clock.now = T0.plusSeconds(10);
        s.testImpact().markRunning(a, TiaStoreContract.HEAD); // a recomputation that never finished
        long b = running(s, clock, "d2", T0);
        s.analyses().complete(b, StoreContract.sampleImpact());
        clock.now = T0.plusSeconds(1000);
        s.testImpact().markRunning(b, TiaStoreContract.HEAD); // started after the cutoff: alive
        long c = running(s, clock, "d3", T0);
        s.analyses().complete(c, StoreContract.sampleImpact());
        s.testImpact().complete(c, TiaStoreContract.HEAD, TiaStoreContract.sample(1)); // finished: untouched

        List<Long> changed = s.testImpact().interruptRunningBefore(T0.plusSeconds(500), MSG);
        assertEquals(List.of(a), changed);
        TiaRun run = s.testImpact().findRun(a).orElseThrow();
        assertEquals(TiaStatus.INTERRUPTED, run.status());
        assertEquals(MSG, run.error());
        assertTrue(s.testImpact().report(a).isPresent(), "earlier results stay readable");
        assertEquals(TiaStatus.RUNNING, s.testImpact().findRun(b).orElseThrow().status());
        assertEquals(TiaStatus.COMPLETED, s.testImpact().findRun(c).orElseThrow().status());
        assertTrue(s.testImpact().interruptRunningBefore(T0.plusSeconds(500), MSG).isEmpty());
    }
}
