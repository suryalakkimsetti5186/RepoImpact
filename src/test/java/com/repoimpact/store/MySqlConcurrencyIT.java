package com.repoimpact.store;

import com.repoimpact.it.MySqlSupport;
import com.repoimpact.it.MySqlTestKit;
import com.repoimpact.impact.CommitImpact;
import com.repoimpact.tia.TestImpactReport;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * InnoDB locking, isolation, fencing, rollback and restart behaviour of the JDBC stores, on a real MySQL. Every
 * contender uses its own store instance and its own connection pool, as separate application instances would.
 */
class MySqlConcurrencyIT {

    private static final int THREADS = 16;

    private static <T> List<T> inParallel(int n, java.util.function.IntFunction<Callable<T>> work) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(n);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                Callable<T> c = work.apply(i);
                futures.add(pool.submit(() -> {
                    go.await();
                    return c.call();
                }));
            }
            go.countDown();
            List<T> out = new ArrayList<>();
            for (Future<T> f : futures) {
                out.add(f.get(120, TimeUnit.SECONDS));
            }
            return out;
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void sixteenInstancesClaimingOneLeaseProduceExactlyOneOwnerEveryRound() throws Exception {
        MySqlSupport.Database db = MySqlSupport.newDatabase();
        DataSource[] sources = new DataSource[THREADS];
        for (int i = 0; i < THREADS; i++) {
            sources[i] = db.dataSource();
        }
        for (int round = 0; round < 10; round++) {
            String key = "ANALYSIS:" + (round + 1);
            List<Boolean> wins = inParallel(THREADS, i -> () ->
                    new JdbcLeaseStore(sources[i]).acquire(key, "node-" + i + "/" + key, Duration.ofSeconds(60)).isPresent());
            assertEquals(1, wins.stream().filter(b -> b).count(), "round " + round);
            assertEquals(1, MySqlSupport.queryLong(sources[0],
                    "SELECT COUNT(*) FROM run_lease WHERE lease_key = '" + key + "'"));
        }
    }

    @Test
    void aTakeoverOfAnExpiredLeaseUnderContentionHasOneWinner() throws Exception {
        MySqlSupport.Database db = MySqlSupport.newDatabase();
        DataSource ds = db.dataSource();
        new JdbcLeaseStore(ds).acquire("EXECUTION:1", "dead/1", Duration.ofSeconds(60)).orElseThrow();
        MySqlTestKit.expireRow(ds, "EXECUTION:1");
        List<Boolean> wins = inParallel(THREADS, i -> () ->
                new JdbcLeaseStore(db.dataSource()).acquire("EXECUTION:1", "live-" + i + "/1", Duration.ofSeconds(60)).isPresent());
        assertEquals(1, wins.stream().filter(b -> b).count());
    }

    @Test
    void aStaleWorkerIsFencedOutAndItsRefusedWritesLeaveNothingBehind() {
        MySqlSupport.Database db = MySqlSupport.newDatabase();
        DataSource ds = db.dataSource();
        JdbcLeaseStore leases = new JdbcLeaseStore(ds);
        JdbcAnalysisStore analyses = new JdbcAnalysisStore(ds);
        long id = analyses.accept(StoreFixtures.pullRequest("d-fence")).runId();
        String key = LeaseKeys.analysis(id);

        Lease a = leases.acquire(key, "A/1", Duration.ofSeconds(60)).orElseThrow();
        analyses.markRunning(id, a);
        long events = MySqlSupport.queryLong(ds, "SELECT COUNT(*) FROM workflow_event WHERE analysis_id = " + id);

        MySqlTestKit.expireRow(ds, key);
        Lease b = leases.acquire(key, "B/1", Duration.ofSeconds(60)).orElseThrow();

        CommitImpact impact = StoreFixtures.sampleImpact();
        assertThrows(LeaseLostException.class, () -> analyses.complete(id, impact, a));
        assertThrows(LeaseLostException.class, () -> analyses.fail(id, "stale", a));
        assertEquals("RUNNING", analyses.find(id).orElseThrow().status().name());
        assertEquals(events, MySqlSupport.queryLong(ds, "SELECT COUNT(*) FROM workflow_event WHERE analysis_id = " + id),
                "a refused write must not add history");

        analyses.complete(id, impact, b);
        assertEquals("COMPLETED", analyses.find(id).orElseThrow().status().name());
        assertThrows(LeaseLostException.class, () -> analyses.fail(id, "late", a));
    }

    @Test
    void cancelAndMarkRunningRaceToExactlyOneWinner() throws Exception {
        MySqlSupport.Database db = MySqlSupport.newDatabase();
        DataSource ds = db.dataSource();
        JdbcAnalysisStore setup = new JdbcAnalysisStore(ds);
        AtomicInteger cancelled = new AtomicInteger();
        AtomicInteger started = new AtomicInteger();
        for (int i = 0; i < 40; i++) {
            long id = setup.accept(StoreFixtures.pullRequest("race-" + i)).runId();
            List<Boolean> r = inParallel(2, k -> () -> {
                JdbcAnalysisStore s = new JdbcAnalysisStore(db.dataSource());
                if (k == 0) {
                    return s.cancel(id, "operator");
                }
                try {
                    s.markRunning(id);
                    return true;
                } catch (RuntimeException e) {
                    return false;
                }
            });
            String status = setup.find(id).orElseThrow().status().name();
            if (status.equals("CANCELLED")) {
                cancelled.incrementAndGet();
                assertTrue(r.get(0));
            } else {
                started.incrementAndGet();
                assertEquals("RUNNING", status);
                assertFalse(r.get(0), "a cancellation that lost the race must report false");
            }
        }
        assertEquals(40, cancelled.get() + started.get());
    }

    @Test
    void sixteenConcurrentDeliveriesOfOneEventCreateExactlyOneRun() throws Exception {
        MySqlSupport.Database db = MySqlSupport.newDatabase();
        DataSource ds = db.dataSource();
        List<AcceptResult> results = inParallel(THREADS, i -> () ->
                new JdbcAnalysisStore(db.dataSource()).acceptEvent(StoreFixtures.pullRequest("same-delivery")));
        assertEquals(1, results.stream().filter(AcceptResult::created).count());
        assertEquals(1, results.stream().map(AcceptResult::runId).distinct().count());
        assertEquals(1, MySqlSupport.queryLong(ds, "SELECT COUNT(*) FROM analysis_run"));
    }

    @Test
    void aFailedTestImpactCompletionRollsBackEverything() {
        MySqlSupport.Database db = MySqlSupport.newDatabase();
        DataSource ds = db.dataSource();
        JdbcTestImpactStore tia = new JdbcTestImpactStore(ds);
        TestImpactReport report = TiaStoreContract.sample(1);
        long before = MySqlSupport.queryLong(ds, "SELECT COUNT(*) FROM workflow_event");
        try {
            tia.complete(999_999L, TiaStoreContract.HEAD, report);
        } catch (RuntimeException expected) {
            // refusing is fine; leaving partial rows is not
        }
        assertEquals(0, MySqlSupport.queryLong(ds, "SELECT COUNT(*) FROM test_methods"));
        assertEquals(before, MySqlSupport.queryLong(ds, "SELECT COUNT(*) FROM workflow_event"));
    }

    @Test
    void dataAndHeldLeasesSurviveANewConnectionPoolAndNewStores() {
        MySqlSupport.Database db = MySqlSupport.newDatabase();
        DataSource first = db.dataSource();
        JdbcAnalysisStore analyses = new JdbcAnalysisStore(first);
        long id = analyses.accept(StoreFixtures.pullRequest("restart")).runId();
        Lease lease = new JdbcLeaseStore(first).acquire(LeaseKeys.analysis(id), "A/1", Duration.ofSeconds(120)).orElseThrow();
        analyses.markRunning(id, lease);

        DataSource second = db.dataSource(); // a "restarted" application: new pool, new stores
        JdbcAnalysisStore again = new JdbcAnalysisStore(second);
        assertEquals("RUNNING", again.find(id).orElseThrow().status().name());
        JdbcLeaseStore leases = new JdbcLeaseStore(second);
        assertTrue(leases.isHeld(lease));
        assertTrue(leases.acquire(LeaseKeys.analysis(id), "B/1", Duration.ofSeconds(60)).isEmpty());
    }
}
