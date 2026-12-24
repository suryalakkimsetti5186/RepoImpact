package com.repoimpact.store;

import com.repoimpact.it.MySqlSupport;
import com.repoimpact.it.MySqlTestKit;
import com.repoimpact.workflow.LeaseKeeper;
import com.repoimpact.workflow.LeaseRecovery;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Several independent application instances (each with its own connections, stores, lease keeper and instance id) in one
 * JVM against one real MySQL. The same behaviour with separate operating system processes is in MultiProcessIT.
 */
class MultiInstanceIT {

    private static final Duration TTL = Duration.ofSeconds(60);

    /** What one application instance owns. */
    static final class Instance implements AutoCloseable {
        final String id;
        final DataSource ds;
        final JdbcLeaseStore leases;
        final JdbcAnalysisStore analyses;
        final JdbcTestImpactStore testImpact;
        final JdbcTestExecutionStore executions;
        final LeaseKeeper keeper;

        Instance(MySqlSupport.Database db, String id) {
            this.id = id;
            this.ds = db.dataSource();
            this.leases = new JdbcLeaseStore(ds);
            this.analyses = new JdbcAnalysisStore(ds);
            this.testImpact = new JdbcTestImpactStore(ds);
            this.executions = new JdbcTestExecutionStore(ds);
            this.keeper = new LeaseKeeper(leases, id, TTL, Duration.ofSeconds(20));
        }

        LeaseRecovery recovery() {
            return new LeaseRecovery(analyses, testImpact, executions, leases, keeper, Duration.ofSeconds(300), Clock.systemUTC(), null);
        }

        @Override
        public void close() {
            keeper.close();
        }
    }

    @Test
    void instancesHaveIndependentIdentitiesAndEveryAcquisitionHasItsOwnOwner() {
        MySqlSupport.Database db = MySqlSupport.newDatabase();
        try (Instance a = new Instance(db, "node-a"); Instance b = new Instance(db, "node-b")) {
            assertNotEquals(a.keeper.instanceId(), b.keeper.instanceId());
            LeaseKeeper.Held first = a.keeper.acquire(LeaseKeys.analysis(1)).orElseThrow();
            assertTrue(first.lease().owner().startsWith("node-a/"));
            assertTrue(b.keeper.acquire(LeaseKeys.analysis(1)).isEmpty(), "node-b must not take what node-a holds");
            first.close();
            LeaseKeeper.Held second = b.keeper.acquire(LeaseKeys.analysis(1)).orElseThrow();
            assertTrue(second.lease().owner().startsWith("node-b/"));
            assertNotEquals(first.lease().owner(), second.lease().owner());
        }
    }

    @Test
    void threeInstancesSchedulingTheSameBacklogProcessEveryRunExactlyOnce() throws Exception {
        MySqlSupport.Database db = MySqlSupport.newDatabase();
        int runs = 120;
        JdbcAnalysisStore seed = new JdbcAnalysisStore(db.dataSource());
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < runs; i++) {
            ids.add(seed.accept(StoreFixtures.pullRequest("backlog-" + i)).runId());
        }
        ConcurrentHashMap<Long, String> processedBy = new ConcurrentHashMap<>();
        ConcurrentHashMap<Long, Integer> times = new ConcurrentHashMap<>();
        ExecutorService pool = Executors.newFixedThreadPool(3);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (String name : List.of("node-a", "node-b", "node-c")) {
            futures.add(pool.submit(() -> {
                try (Instance inst = new Instance(db, name)) {
                    go.await();
                    for (long id : ids) {
                        Optional<LeaseKeeper.Held> held = inst.keeper.acquire(LeaseKeys.analysis(id));
                        if (held.isEmpty()) {
                            continue;
                        }
                        try (LeaseKeeper.Held h = held.get()) {
                            try {
                                inst.analyses.markRunning(id, h.lease());
                            } catch (IllegalTransitionException alreadyDone) {
                                continue; // another instance finished this run and released its lease first
                            }
                            inst.analyses.complete(id, StoreFixtures.sampleImpact(), h.lease());
                            processedBy.put(id, name);
                            times.merge(id, 1, Integer::sum);
                        }
                    }
                }
                return null;
            }));
        }
        go.countDown();
        for (Future<?> f : futures) {
            f.get(180, TimeUnit.SECONDS);
        }
        pool.shutdownNow();
        assertEquals(runs, processedBy.size(), "every run is processed");
        assertTrue(times.values().stream().allMatch(n -> n == 1), "no run is processed twice");
        assertEquals(runs, MySqlSupport.queryLong(db.dataSource(),
                "SELECT COUNT(*) FROM analysis_run WHERE status = 'COMPLETED'"));
        Set<String> workers = new HashSet<>(processedBy.values());
        assertFalse(workers.isEmpty());
        assertEquals(0, MySqlSupport.queryLong(db.dataSource(), "SELECT COUNT(*) FROM run_lease"), "leases are all released");
    }

    @Test
    void aSurvivingInstanceRecoversTheRunsOfAStoppedOneAndTheStoppedWorkerIsFenced() {
        MySqlSupport.Database db = MySqlSupport.newDatabase();
        try (Instance dead = new Instance(db, "node-dead"); Instance live = new Instance(db, "node-live")) {
            List<Long> ids = new ArrayList<>();
            List<Lease> staleLeases = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                long id = dead.analyses.accept(StoreFixtures.pullRequest("r" + i)).runId();
                Lease l = dead.keeper.acquire(LeaseKeys.analysis(id)).orElseThrow().lease();
                dead.analyses.markRunning(id, l);
                ids.add(id);
                staleLeases.add(l);
            }
            long liveRun = live.analyses.accept(StoreFixtures.pullRequest("live")).runId();
            live.analyses.markRunning(liveRun, live.keeper.acquire(LeaseKeys.analysis(liveRun)).orElseThrow().lease());

            // Nothing is expired: recovery must leave every run alone.
            LeaseRecovery.Result early = live.recovery().recover();
            assertEquals(0, early.total());
            assertTrue(early.skippedValid() >= 6);

            for (long id : ids) {
                MySqlTestKit.expireRow(dead.ds, LeaseKeys.analysis(id));
            }
            LeaseRecovery.Result r = live.recovery().recover();
            assertEquals(new HashSet<>(ids), new HashSet<>(r.analyses()));
            assertEquals("RUNNING", live.analyses.find(liveRun).orElseThrow().status().name(), "a live worker is never touched");

            for (int i = 0; i < ids.size(); i++) {
                long id = ids.get(i);
                Lease stale = staleLeases.get(i);
                assertEquals("INTERRUPTED", live.analyses.find(id).orElseThrow().status().name());
                assertThrows(LeaseLostException.class, () -> dead.analyses.complete(id, StoreFixtures.sampleImpact(), stale));
                assertThrows(LeaseLostException.class, () -> dead.analyses.fail(id, "late", stale));
                assertEquals("INTERRUPTED", live.analyses.find(id).orElseThrow().status().name(), "stale write was rejected");
            }
            assertEquals(0, live.recovery().recover().total(), "a second pass finds nothing: no duplicate recovery");
        }
    }

    @Test
    void twoInstancesRecoveringAtTheSameTimeInterruptEachRunOnce() throws Exception {
        MySqlSupport.Database db = MySqlSupport.newDatabase();
        try (Instance dead = new Instance(db, "node-dead"); Instance x = new Instance(db, "node-x"); Instance y = new Instance(db, "node-y")) {
            for (int i = 0; i < 30; i++) {
                long id = dead.analyses.accept(StoreFixtures.pullRequest("c" + i)).runId();
                dead.analyses.markRunning(id, dead.keeper.acquire(LeaseKeys.analysis(id)).orElseThrow().lease());
                MySqlTestKit.expireRow(dead.ds, LeaseKeys.analysis(id));
            }
            ExecutorService pool = Executors.newFixedThreadPool(2);
            CountDownLatch go = new CountDownLatch(1);
            Future<LeaseRecovery.Result> fx = pool.submit(() -> { go.await(); return x.recovery().recover(); });
            Future<LeaseRecovery.Result> fy = pool.submit(() -> { go.await(); return y.recovery().recover(); });
            go.countDown();
            LeaseRecovery.Result rx = fx.get(120, TimeUnit.SECONDS);
            LeaseRecovery.Result ry = fy.get(120, TimeUnit.SECONDS);
            pool.shutdownNow();
            Set<Long> all = new HashSet<>(rx.analyses());
            int overlap = 0;
            for (Long id : ry.analyses()) {
                if (!all.add(id)) {
                    overlap++;
                }
            }
            assertEquals(0, overlap, "a run is interrupted by exactly one recovering instance");
            assertEquals(30, all.size());
            assertEquals(30, MySqlSupport.queryLong(dead.ds, "SELECT COUNT(*) FROM analysis_run WHERE status = 'INTERRUPTED'"));
            assertEquals(30, MySqlSupport.queryLong(dead.ds, "SELECT COUNT(*) FROM workflow_event WHERE to_status = 'INTERRUPTED'"),
                    "one history event per interruption");
        }
    }

    @Test
    void aGracefulShutdownReleasesLeasesAndARestartedInstanceGetsNewOwnership() {
        MySqlSupport.Database db = MySqlSupport.newDatabase();
        Lease beforeRestart;
        try (Instance first = new Instance(db, "node-a")) {
            long id = first.analyses.accept(StoreFixtures.pullRequest("shutdown")).runId();
            beforeRestart = first.keeper.acquire(LeaseKeys.analysis(id)).orElseThrow().lease();
            first.analyses.markRunning(id, beforeRestart);
            assertEquals(1, MySqlSupport.queryLong(first.ds, "SELECT COUNT(*) FROM run_lease"));
        } // close(): shutdown during execution gives the lease back
        DataSource ds = db.dataSource();
        assertEquals(0, MySqlSupport.queryLong(ds, "SELECT COUNT(*) FROM run_lease"));
        try (Instance restarted = new Instance(db, "node-a")) { // same instance id after a restart
            assertFalse(restarted.leases.isHeld(beforeRestart), "the old lease is gone");
            long id = MySqlSupport.queryLong(ds, "SELECT id FROM analysis_run");
            Lease again = restarted.keeper.acquire(LeaseKeys.analysis(id)).orElseThrow().lease();
            assertFalse(beforeRestart.owner().equals(again.owner()), "ownership is per acquisition, not per instance id");
            assertThrows(LeaseLostException.class,
                    () -> restarted.analyses.complete(id, StoreFixtures.sampleImpact(), beforeRestart));
        }
    }
}
