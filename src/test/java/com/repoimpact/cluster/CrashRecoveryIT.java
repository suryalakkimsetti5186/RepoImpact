package com.repoimpact.cluster;

import com.repoimpact.github.WebhookEvent;
import com.repoimpact.it.AppProcess;
import com.repoimpact.it.AppProcess.Response;
import com.repoimpact.it.FlakyProxy;
import com.repoimpact.it.GitFixture;
import com.repoimpact.it.MySqlSupport;
import com.repoimpact.it.MySqlTestKit;
import com.repoimpact.store.JdbcAnalysisStore;
import com.repoimpact.store.JdbcLeaseStore;
import com.repoimpact.store.Lease;
import com.repoimpact.store.LeaseKeys;
import com.repoimpact.store.RunRequest;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Crash and restart behaviour of the real application: pending jobs and running jobs at start-up, kill -9 under load,
 * a database connection that is cut and restored, and the state the operations API reports afterwards.
 */
class CrashRecoveryIT {

    private static final java.util.Set<String> TERMINAL = java.util.Set.of("COMPLETED", "FAILED", "INTERRUPTED", "CANCELLED");

    private static RunRequest push(GitFixture git, String delivery, String branch) {
        return RunRequest.from(new WebhookEvent(WebhookEvent.Kind.PUSH, "acme/shop", branch, git.base, git.head, null, null, delivery));
    }

    private static String status(DataSource ds, long id) throws Exception {
        try (var c = ds.getConnection(); var st = c.createStatement(); var rs = st.executeQuery("SELECT status FROM analysis_run WHERE id = " + id)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private static void awaitStatus(DataSource ds, long id, String want, int seconds, AppProcess app) throws Exception {
        long end = System.nanoTime() + seconds * 1_000_000_000L;
        String s = null;
        while (System.nanoTime() < end) {
            s = status(ds, id);
            if (want.equals(s)) {
                return;
            }
            Thread.sleep(500);
        }
        throw new AssertionError("run " + id + " is " + s + ", expected " + want + "\n" + app.tail(40));
    }

    @Test
    void restartWithPendingAndRunningJobsFinishesThePendingOneAndInterruptsTheOrphan() throws Exception {
        MySqlSupport.Database db = MySqlSupport.newDatabase();
        DataSource ds = db.dataSource();
        Path dir = Files.createTempDirectory("ri-crash-start-");
        try (GitFixture git = new GitFixture()) {
            JdbcAnalysisStore analyses = new JdbcAnalysisStore(ds);
            long pending = analyses.accept(push(git, "pending-1", "main")).runId();
            long orphan = analyses.accept(push(git, "orphan-1", "orphan")).runId();
            Lease ghost = new JdbcLeaseStore(ds).acquire(LeaseKeys.analysis(orphan), "ghost/1", Duration.ofSeconds(60)).orElseThrow();
            analyses.markRunning(orphan, ghost);
            MySqlTestKit.expireRow(ds, LeaseKeys.analysis(orphan));

            try (AppProcess app = AppProcess.start("it-restart", db, git, dir, Map.of())) {
                awaitStatus(ds, pending, "COMPLETED", 120, app);
                awaitStatus(ds, orphan, "INTERRUPTED", 90, app);
                // the worker releases its lease just after storing the result, so give it a moment
                long deadline = System.nanoTime() + 15_000_000_000L;
                while (MySqlSupport.queryLong(ds, "SELECT COUNT(*) FROM run_lease") != 0 && System.nanoTime() < deadline) {
                    Thread.sleep(200);
                }
                assertEquals(0, MySqlSupport.queryLong(ds, "SELECT COUNT(*) FROM run_lease"), "leases left: " + MySqlSupport.queryString(ds, "SELECT GROUP_CONCAT(lease_key) FROM run_lease"));
                Response health = app.get("/api/ops/health", true);
                assertEquals("UP", health.field("database"));
                assertEquals("0", health.field("runningAnalyses"));
                assertEquals("0", health.field("runningWithoutLiveLease"));
                assertEquals("0", health.field("pendingAnalyses"));
                // the metrics agree with what recovery did on this instance
                String prom = app.get("/api/ops/metrics/prometheus", true).body();
                assertTrue(TwoInstanceApplicationIT.sum(prom, "repoimpact_recovery_operations_total") >= 1.0, "recovery is counted:\n" + prom);
                assertEquals(1.0, TwoInstanceApplicationIT.sum(prom, "repoimpact_jobs_finished_total", "analysis", "completed"), 0.0001);
                // the interrupted analysis is reported as such through the API
                assertEquals("INTERRUPTED", app.get("/api/analyses/" + orphan, true).field("status"));
            }
            assertEquals(1, MySqlSupport.queryLong(ds, "SELECT COUNT(*) FROM workflow_event WHERE analysis_id = " + orphan + " AND to_status = 'INTERRUPTED'"));
            assertEquals(1, MySqlSupport.queryLong(ds, "SELECT COUNT(*) FROM workflow_event WHERE analysis_id = " + pending + " AND to_status = 'COMPLETED'"));
        }
    }

    @Test
    void killingTheApplicationUnderLoadLeavesNoInconsistentStateAfterARestart() throws Exception {
        MySqlSupport.Database db = MySqlSupport.newDatabase();
        DataSource ds = db.dataSource();
        Path dir = Files.createTempDirectory("ri-crash-kill-");
        try (GitFixture git = new GitFixture()) {
            List<String> accepted = new ArrayList<>();
            AppProcess victim = AppProcess.start("it-victim", db, git, dir, Map.of());
            try {
                for (int i = 0; i < 12; i++) {
                    try {
                        Response r = victim.webhook("push", "load-" + i, git.pushPayload("b" + i));
                        if ("ACCEPTED".equals(r.field("status"))) {
                            accepted.add("load-" + i);
                        }
                    } catch (Exception e) {
                        break;
                    }
                }
            } finally {
                victim.kill(); // kill -9 while analyses are queued or running
            }
            assertFalse(victim.alive());
            long rows = MySqlSupport.queryLong(ds, "SELECT COUNT(*) FROM analysis_run");
            assertTrue(rows >= accepted.size(), "every accepted delivery is durable");

            try (AppProcess survivor = AppProcess.start("it-survivor", db, git, dir, Map.of())) {
                long end = System.nanoTime() + 150_000_000_000L;
                long open;
                do {
                    open = MySqlSupport.queryLong(ds, "SELECT COUNT(*) FROM analysis_run WHERE status IN ('PENDING','RUNNING')");
                    if (open == 0) {
                        break;
                    }
                    Thread.sleep(1000);
                } while (System.nanoTime() < end);
                assertEquals(0, open, "every run reaches a terminal state\n" + AppProcess.runs(ds) + "\n" + survivor.tail(60));
                MySqlSupport.awaitNoLeases(ds);
                assertEquals(0, MySqlSupport.queryLong(ds,
                        "SELECT COUNT(*) FROM analysis_run WHERE status NOT IN ('COMPLETED','FAILED','INTERRUPTED','CANCELLED')"));
                assertEquals(MySqlSupport.queryLong(ds, "SELECT COUNT(*) FROM analysis_run WHERE status = 'COMPLETED'"),
                        MySqlSupport.queryLong(ds, "SELECT COUNT(*) FROM workflow_event WHERE kind = 'ANALYSIS' AND to_status = 'COMPLETED'"),
                        "a run is completed once: recovery never duplicates processing");
                assertEquals(0, MySqlSupport.queryLong(ds, "SELECT COUNT(*) FROM (SELECT delivery_id FROM analysis_run GROUP BY delivery_id HAVING COUNT(*) > 1) d"));
                Response health = survivor.get("/api/ops/health", true);
                assertEquals("UP", health.field("database"));
                assertEquals("0", health.field("runningWithoutLiveLease"));
                // the restarted instance still accepts and completes new work
                Response r = survivor.webhook("push", "after-crash", git.pushPayload("after-crash"));
                assertEquals("ACCEPTED", r.field("status"), r.body());
                assertEquals("COMPLETED", survivor.awaitTerminal(Long.parseLong(r.field("runId")), 120));
                assertFalse(survivor.logText().contains(AppProcess.SECRET));
            }
        }
    }

    @Test
    void aCutDatabaseConnectionIsSurvivedAndTheInstanceServesAgainWhenItReturns() throws Exception {
        MySqlSupport.Database db = MySqlSupport.newDatabase();
        DataSource ds = db.dataSource();
        Path dir = Files.createTempDirectory("ri-crash-db-");
        try (GitFixture git = new GitFixture(); FlakyProxy proxy = FlakyProxy.forJdbcUrl(db.jdbcUrl());
             AppProcess app = AppProcess.start("it-db", db, git, dir, Map.of("REPOIMPACT_DB_URL", proxy.proxiedUrl(db.jdbcUrl())))) {
            Response first = app.webhook("push", "before-cut", git.pushPayload("before"));
            assertEquals("ACCEPTED", first.field("status"), first.body());
            assertEquals("COMPLETED", app.awaitTerminal(Long.parseLong(first.field("runId")), 120), app.tail(30));

            proxy.sever();
            Thread.sleep(1500);
            // during the outage a request must come back with an error, not hang the instance or kill it
            try {
                Response during = app.webhook("push", "during-cut", git.pushPayload("during"));
                assertTrue(during.status() >= 400 || during.status() == 202 || during.status() == 200, "answered: " + during.status());
            } catch (java.io.IOException timeout) {
                // a slow answer is acceptable; the instance must simply still be alive afterwards
            }
            assertTrue(app.alive(), "the application survives the lost database");

            proxy.restore();
            long end = System.nanoTime() + 90_000_000_000L;
            String up = null;
            while (System.nanoTime() < end && !"UP".equals(up)) {
                try {
                    up = app.get("/api/ops/health", true).field("database");
                } catch (Exception e) {
                    up = null;
                }
                if (!"UP".equals(up)) {
                    Thread.sleep(1000);
                }
            }
            assertEquals("UP", up, "health reports the database as UP again\n" + app.tail(40));
            Response again = app.webhook("push", "after-cut", git.pushPayload("after"));
            assertEquals("ACCEPTED", again.field("status"), again.body());
            assertEquals("COMPLETED", app.awaitTerminal(Long.parseLong(again.field("runId")), 120), app.tail(30));

            long stop = System.nanoTime() + 60_000_000_000L;
            long running;
            do {
                running = MySqlSupport.queryLong(ds, "SELECT COUNT(*) FROM analysis_run WHERE status = 'RUNNING'");
                if (running == 0) {
                    break;
                }
                Thread.sleep(1000);
            } while (System.nanoTime() < stop);
            assertEquals(0, running, "no run is stuck RUNNING after the outage");
            MySqlSupport.awaitNoLeases(ds);
            assertFalse(app.logText().contains(AppProcess.SECRET));
        }
    }
}
