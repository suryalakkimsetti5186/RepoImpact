/*
 * GENERATED from JdbcLeaseRecoveryTest.java: the same tests, run on a real MySQL (InnoDB) instead of H2. Only the database set-up differs.
 * Part of the integration tests (run with: mvn -Pintegration clean verify). Do not edit the logic here; change the original.
 */
package com.repoimpact.store;

import com.repoimpact.it.MySqlSupport;
import com.repoimpact.it.MySqlTestKit;
import javax.sql.DataSource;

import com.repoimpact.exec.ExecutionStatus;
import com.repoimpact.github.WebhookEvent;
import com.repoimpact.store.LeaseTestKit.Hand;
import com.repoimpact.workflow.LeaseKeeper;
import com.repoimpact.workflow.LeaseRecovery;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Runs against a real MySQL (InnoDB) with the real schema.sql and JDBC code. */
class MySqlLeaseRecoveryIT {

    private static final Duration TTL = Duration.ofSeconds(120);
    private static final String HEAD = "b".repeat(40);

    private final DataSource ds = MySqlTestKit.newDatabase();
    private final Hand clock = new Hand();
    private final JdbcLeaseStore leases = new JdbcLeaseStore(ds);
    private final JdbcAnalysisStore analyses = new JdbcAnalysisStore(ds, clock);
    private final JdbcTestExecutionStore executions = new JdbcTestExecutionStore(ds, clock);
    private final JdbcTestImpactStore testImpact = new JdbcTestImpactStore(ds);
    private final JdbcWorkflowHistory history = new JdbcWorkflowHistory(ds);

    private LeaseKeeper keeper(String id) {
        return new LeaseKeeper(leases, id, TTL, Duration.ofSeconds(30));
    }

    private LeaseRecovery recovery(String instance) {
        return new LeaseRecovery(new JdbcAnalysisStore(ds, clock), new JdbcTestImpactStore(ds), new JdbcTestExecutionStore(ds, clock),
                new JdbcLeaseStore(ds), keeper(instance), Duration.ofSeconds(300), clock, null);
    }

    private long analysis(String delivery) {
        return analyses.accept(RunRequest.from(new WebhookEvent(WebhookEvent.Kind.PULL_REQUEST, "acme/shop", "f", "a".repeat(40), HEAD,
                3, "opened", delivery))).runId();
    }

    private long running(String delivery, LeaseKeeper worker) {
        long id = analysis(delivery);
        if (worker == null) {
            analyses.markRunning(id);
        } else {
            analyses.markRunning(id, worker.acquire(LeaseKeys.analysis(id)).orElseThrow().lease());
        }
        return id;
    }

    @Test
    void onlyRunsWhoseLeaseExpiredAreInterruptedOnTheDatabase() {
        long expired = running("a", keeper("dead"));
        long alive = running("b", keeper("alive"));
        long legacyYoung = running("c", null);
        MySqlTestKit.expireRow(ds, LeaseKeys.analysis(expired));

        LeaseRecovery.Result r = recovery("node-b").recover();

        assertEquals(List.of(expired), r.analyses());
        assertEquals(RunStatus.INTERRUPTED, analyses.find(expired).orElseThrow().status());
        assertEquals(RunStatus.RUNNING, analyses.find(alive).orElseThrow().status());
        assertEquals(RunStatus.RUNNING, analyses.find(legacyYoung).orElseThrow().status());
        assertEquals(1, r.skippedValid());
        assertEquals(1, r.skippedYoung());
        assertTrue(leases.find(LeaseKeys.analysis(expired)).isEmpty(), "recovery's own short lease is released");
        assertTrue(leases.find(LeaseKeys.analysis(alive)).isPresent(), "the live worker's lease is untouched");
    }

    @Test
    void aLegacyRunWithoutALeaseIsInterruptedOnceItIsOlderThanTheGrace() {
        long id = running("legacy", null);
        clock.advance(Duration.ofSeconds(301));
        assertEquals(List.of(id), recovery("node-b").recover().analyses());
        assertEquals(RunStatus.INTERRUPTED, analyses.find(id).orElseThrow().status());
    }

    @Test
    void executionsAndTestImpactRunsAreRecoveredToo() {
        long analysis = TiaStoreContract.newRun(analyses, "x");
        analyses.complete(analysis, StoreContract.sampleImpact());
        long exec = executions.enqueue(TestExecutionStoreContract.queued(analysis)).run().id();
        keeper("dead").acquire(LeaseKeys.execution(exec)).orElseThrow();
        keeper("dead").acquire(LeaseKeys.testImpact(analysis)).orElseThrow();
        testImpact.markRunning(analysis, analyses.find(analysis).orElseThrow().headSha());
        MySqlTestKit.expireRow(ds, LeaseKeys.execution(exec));
        MySqlTestKit.expireRow(ds, LeaseKeys.testImpact(analysis));

        LeaseRecovery.Result r = recovery("node-b").recover();

        assertEquals(List.of(exec), r.executions());
        assertEquals(List.of(analysis), r.testImpact());
        assertEquals(ExecutionStatus.INTERRUPTED, executions.find(exec).orElseThrow().status());
        assertEquals(TiaStatus.INTERRUPTED, testImpact.findRun(analysis).orElseThrow().status());
    }

    @Test
    void twoInstancesRecoveringConcurrentlyInterruptEachRunExactlyOnce() throws Exception {
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            long id = running("r" + i, keeper("dead"));
            MySqlTestKit.expireRow(ds, LeaseKeys.analysis(id));
            ids.add(id);
        }
        LeaseRecovery b = recovery("node-b");
        LeaseRecovery c = recovery("node-c");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        int interrupted = 0;
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<LeaseRecovery.Result>> results = new ArrayList<>();
            for (LeaseRecovery r : List.of(b, c)) {
                results.add(pool.submit(() -> {
                    go.await();
                    return r.recover();
                }));
            }
            go.countDown();
            for (Future<LeaseRecovery.Result> f : results) {
                interrupted += f.get().analyses().size();
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(ids.size(), interrupted);
        for (long id : ids) {
            assertEquals(1, history.forAnalysis(id).stream().filter(e -> "INTERRUPTED".equals(e.toStatus())).count());
        }
    }

    @Test
    void aStaleWorkerIsRefusedAfterTheRecoveryEvenThoughItsOwnerStringIsStillStored() {
        LeaseKeeper dead = keeper("dead");
        long id = analysis("s");
        LeaseKeeper.Held held = dead.acquire(LeaseKeys.analysis(id)).orElseThrow();
        analyses.markRunning(id, held.lease());
        MySqlTestKit.expireRow(ds, LeaseKeys.analysis(id));
        recovery("node-b").recover();

        assertThrows(LeaseLostException.class, () -> analyses.complete(id, StoreContract.sampleImpact(), held.lease()));
        assertEquals(RunStatus.INTERRUPTED, analyses.find(id).orElseThrow().status());
    }

    @Test
    void theHeartbeatExtendsTheDatabaseLeaseAndReportsALostOne() {
        LeaseKeeper k = keeper("node-a");
        LeaseKeeper.Held held = k.acquire(LeaseKeys.analysis(1)).orElseThrow();
        assertEquals(0, k.renewAll());
        assertFalse(leases.find(LeaseKeys.analysis(1)).orElseThrow().expired());
        assertTrue(leases.isHeld(held.lease()));

        MySqlTestKit.expireRow(ds, LeaseKeys.analysis(1));
        assertEquals(1, k.renewAll(), "an expired lease is reported lost, not revived");
        assertTrue(held.lost());
    }

    @Test
    void aLeaseSurvivesARestartOfTheApplicationBecauseItLivesInTheDatabase() {
        Lease lease = new JdbcLeaseStore(ds).acquire(LeaseKeys.analysis(7), "node-a/1", TTL).orElseThrow();
        // a "restart": every store object is rebuilt on the same database
        JdbcLeaseStore after = new JdbcLeaseStore(ds);
        assertTrue(after.isHeld(lease));
        assertTrue(after.acquire(LeaseKeys.analysis(7), "node-a/2", TTL).isEmpty(), "the old lease still blocks a new owner");
        assertEquals("node-a/1", after.find(LeaseKeys.analysis(7)).orElseThrow().lease().owner());
        MySqlTestKit.expireRow(ds, LeaseKeys.analysis(7));
        assertTrue(after.acquire(LeaseKeys.analysis(7), "node-a/2", TTL).isPresent(), "until it expires");
    }

    @Test
    void aStartingInstanceDoesNotInterruptRunsLeasedByAnotherLiveInstance() {
        long id = running("live", keeper("node-a"));
        LeaseRecovery.Result r = recovery("node-a-restarted").recover();
        assertEquals(0, r.total());
        assertEquals(RunStatus.RUNNING, analyses.find(id).orElseThrow().status());
    }

    /** A database written by Phase 7.5a has no run_lease table: the idempotent schema adds it and keeps all data. */
    @Test
    void aPhase75aDatabaseIsUpgradedByTheSchemaWithoutLosingData() throws Exception {
        long id = analysis("old");
        analyses.complete(id, StoreContract.sampleImpact());
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            st.execute("DROP TABLE run_lease");
        }
        MySqlSupport.applySchema(ds);

        assertEquals(RunStatus.COMPLETED, analyses.find(id).orElseThrow().status());
        assertTrue(new JdbcLeaseStore(ds).acquire(LeaseKeys.analysis(id), "node-a/1", TTL).isPresent());
    }
}
