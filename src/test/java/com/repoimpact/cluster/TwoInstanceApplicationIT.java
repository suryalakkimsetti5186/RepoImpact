package com.repoimpact.cluster;

import com.repoimpact.it.AppProcess;
import com.repoimpact.it.AppProcess.Response;
import com.repoimpact.it.GitFixture;
import com.repoimpact.it.MySqlSupport;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Two real application processes (the packaged jar, distinct ports and instance ids) on one real MySQL, fed by signed
 * webhooks and cloning from a local git folder that stands in for GitHub.
 */
public class TwoInstanceApplicationIT {

    public static double sum(String prometheus, String name, String... labels) {
        double total = 0;
        Matcher m = Pattern.compile("^" + Pattern.quote(name) + "(\\{[^}]*\\})?\\s+([-0-9.eE+]+)\\s*$", Pattern.MULTILINE).matcher(prometheus);
        while (m.find()) {
            String l = m.group(1) == null ? "" : m.group(1);
            boolean all = true;
            for (String want : labels) {
                all &= l.contains(want);
            }
            if (all) {
                total += Double.parseDouble(m.group(2));
            }
        }
        return total;
    }

    @Test
    void oneDeliveryPostedToBothInstancesAtOnceIsAcceptedOnceAndAnalysedOnce() throws Exception {
        MySqlSupport.Database db = MySqlSupport.newDatabase();
        DataSource ds = db.dataSource();
        Path dir = Files.createTempDirectory("ri-two-");
        try (GitFixture git = new GitFixture();
             AppProcess a = AppProcess.start("it-a", db, git, dir, Map.of());
             AppProcess b = AppProcess.start("it-b", db, git, dir, Map.of())) {
            assertFalse(a.instanceId.equals(b.instanceId));
            String body = git.pushPayload();
            ExecutorService pool = Executors.newFixedThreadPool(8);
            List<Future<Response>> posts = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                AppProcess target = i % 2 == 0 ? a : b;
                Callable<Response> c = () -> target.webhook("push", "same-delivery-1", body);
                posts.add(pool.submit(c));
            }
            long accepted = 0;
            long duplicate = 0;
            Long runId = null;
            for (Future<Response> f : posts) {
                Response r = f.get(60, TimeUnit.SECONDS);
                String status = r.field("status");
                if ("ACCEPTED".equals(status)) {
                    accepted++;
                    assertEquals(202, r.status());
                } else if ("DUPLICATE".equals(status)) {
                    duplicate++;
                    assertEquals(200, r.status());
                } else {
                    throw new AssertionError("unexpected webhook answer " + r.status() + " " + r.body());
                }
                runId = Long.valueOf(r.field("runId"));
            }
            pool.shutdownNow();
            assertEquals(1, accepted, "exactly one instance accepts the delivery");
            assertEquals(7, duplicate);
            assertNotNull(runId);

            assertEquals("COMPLETED", a.awaitTerminal(runId, 120), a.tail(30));
            assertEquals("COMPLETED", b.awaitTerminal(runId, 10), "both instances see the same state");
            assertEquals(1, MySqlSupport.queryLong(ds, "SELECT COUNT(*) FROM analysis_run"));
            assertEquals(1, MySqlSupport.queryLong(ds, "SELECT COUNT(*) FROM workflow_event WHERE kind = 'ANALYSIS' AND to_status = 'COMPLETED'"));
            MySqlSupport.awaitNoLeases(ds);

            // Observability: both instances answer, and exactly one analysis job finished in the whole cluster.
            for (AppProcess app : List.of(a, b)) {
                Response health = app.get("/api/ops/health", true);
                assertEquals(200, health.status());
                assertEquals("UP", health.field("database"));
                assertEquals(200, app.get("/api/ops/metrics", true).status());
                assertEquals(401, app.get("/api/ops/health", false).status(), "ops endpoints need the admin login");
            }
            String ma = a.get("/api/ops/metrics/prometheus", true).body();
            String mb = b.get("/api/ops/metrics/prometheus", true).body();
            double finished = sum(ma, "repoimpact_jobs_finished_total", "analysis", "completed")
                    + sum(mb, "repoimpact_jobs_finished_total", "analysis", "completed");
            assertEquals(1.0, finished, 0.0001);
            assertFalse((ma + mb).contains(AppProcess.SECRET), "metrics never carry the webhook secret");
        } finally {
            // temp folders are left for inspection on failure only when the OS keeps them
        }
    }

    @Test
    void manyDistinctEventsSpreadOverBothInstancesAreEachAnalysedOnce() throws Exception {
        MySqlSupport.Database db = MySqlSupport.newDatabase();
        DataSource ds = db.dataSource();
        Path dir = Files.createTempDirectory("ri-two-many-");
        try (GitFixture git = new GitFixture();
             AppProcess a = AppProcess.start("it-a", db, git, dir, Map.of());
             AppProcess b = AppProcess.start("it-b", db, git, dir, Map.of())) {
            int n = 10;
            ExecutorService pool = Executors.newFixedThreadPool(6);
            List<Future<Response>> posts = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                final int k = i;
                AppProcess target = i % 2 == 0 ? a : b;
                posts.add(pool.submit(() -> target.webhook("push", "many-" + k, git.pushPayload("branch-" + k))));
            }
            List<Long> ids = new ArrayList<>();
            for (Future<Response> f : posts) {
                Response r = f.get(60, TimeUnit.SECONDS);
                assertEquals("ACCEPTED", r.field("status"), r.body());
                ids.add(Long.valueOf(r.field("runId")));
            }
            pool.shutdownNow();
            for (long id : ids) {
                assertEquals("COMPLETED", a.awaitTerminal(id, 180),
                        "run " + id + "\n" + AppProcess.runs(ds) + "\n--a--\n" + a.tail(60) + "\n--b--\n" + b.tail(60));
            }
            assertEquals(n, MySqlSupport.queryLong(ds, "SELECT COUNT(*) FROM analysis_run"));
            assertEquals(n, MySqlSupport.queryLong(ds, "SELECT COUNT(*) FROM workflow_event WHERE kind = 'ANALYSIS' AND to_status = 'COMPLETED'"),
                    "each run completed exactly once");
            MySqlSupport.awaitNoLeases(ds);
        }
    }

    @Test
    void forgedAndUnsignedWebhooksAreRejectedByBothInstancesAndCreateNothing() throws Exception {
        MySqlSupport.Database db = MySqlSupport.newDatabase();
        Path dir = Files.createTempDirectory("ri-two-sig-");
        try (GitFixture git = new GitFixture();
             AppProcess a = AppProcess.start("it-a", db, git, dir, Map.of());
             AppProcess b = AppProcess.start("it-b", db, git, dir, Map.of())) {
            String body = git.pushPayload();
            for (AppProcess app : List.of(a, b)) {
                assertEquals(401, app.webhook("push", "forged-1", body, com.repoimpact.github.WebhookSignature.sign("wrong-secret",
                        body.getBytes(java.nio.charset.StandardCharsets.UTF_8))).status());
                assertEquals(401, app.webhook("push", "unsigned-1", body, null).status());
                assertEquals(401, app.webhook("push", "garbage-1", body, "sha256=00").status());
            }
            assertEquals(0, MySqlSupport.queryLong(db.dataSource(), "SELECT COUNT(*) FROM analysis_run"));
            assertTrue(a.get("/api/analyses", false).status() == 401, "analyses need a login");
        }
    }

    @Test
    void oneInstanceShuttingDownGracefullyDoesNotStopTheOther() throws Exception {
        MySqlSupport.Database db = MySqlSupport.newDatabase();
        Path dir = Files.createTempDirectory("ri-two-stop-");
        try (GitFixture git = new GitFixture();
             AppProcess a = AppProcess.start("it-a", db, git, dir, Map.of());
             AppProcess b = AppProcess.start("it-b", db, git, dir, Map.of())) {
            a.stop();
            assertFalse(a.alive());
            Response r = b.webhook("push", "after-stop", git.pushPayload());
            assertEquals("ACCEPTED", r.field("status"), r.body());
            assertEquals("COMPLETED", b.awaitTerminal(Long.parseLong(r.field("runId")), 120), b.tail(30));
            // the worker releases its lease just after storing the result, so give it a moment
            long deadline = System.nanoTime() + 15_000_000_000L;
            while (MySqlSupport.queryLong(db.dataSource(), "SELECT COUNT(*) FROM run_lease") != 0 && System.nanoTime() < deadline) {
                Thread.sleep(200);
            }
            assertEquals(0, MySqlSupport.queryLong(db.dataSource(), "SELECT COUNT(*) FROM run_lease"),
                    "leases left: " + MySqlSupport.queryString(db.dataSource(), "SELECT GROUP_CONCAT(lease_key) FROM run_lease"));
        }
    }
}
