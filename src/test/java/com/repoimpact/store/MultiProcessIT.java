package com.repoimpact.store;

import com.repoimpact.it.ItEnvironment;
import com.repoimpact.it.MySqlSupport;
import com.repoimpact.it.WorkerProcess;
import com.repoimpact.workflow.LeaseKeeper;
import com.repoimpact.workflow.LeaseRecovery;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Independent operating system processes sharing one real MySQL: claiming, kill -9, and recovery. */
class MultiProcessIT {

    private static Process launch(MySqlSupport.Database db, Path log, String... args) throws Exception {
        String cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Path java = Path.of(System.getProperty("java.home"), "bin", ItEnvironment.isWindows() ? "java.exe" : "java");
        List<String> cmd = new ArrayList<>(List.of(java.toString(), "-cp", cp, WorkerProcess.class.getName(), args[0],
                db.jdbcUrl(), db.user(), db.password()));
        for (int i = 1; i < args.length; i++) {
            cmd.add(args[i]);
        }
        return new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(log.toFile()).start();
    }

    @Test
    void threeProcessesClaimingTheSameBacklogProcessEachRunExactlyOnce() throws Exception {
        MySqlSupport.Database db = MySqlSupport.newDatabase();
        int runs = 90;
        JdbcAnalysisStore seed = new JdbcAnalysisStore(db.dataSource());
        for (int i = 0; i < runs; i++) {
            seed.accept(StoreFixtures.pullRequest("p-" + i));
        }
        Path dir = Files.createTempDirectory("ri-proc-");
        List<Process> ps = new ArrayList<>();
        List<Path> results = new ArrayList<>();
        for (String name : List.of("proc-a", "proc-b", "proc-c")) {
            Path out = dir.resolve(name + ".txt");
            results.add(out);
            ps.add(launch(db, dir.resolve(name + ".log"), "claim", name, "1", String.valueOf(runs), out.toString()));
        }
        for (Process p : ps) {
            assertTrue(p.waitFor(240, TimeUnit.SECONDS), "a worker process did not finish");
            assertEquals(0, p.exitValue());
        }
        List<String> all = new ArrayList<>();
        for (Path out : results) {
            if (Files.exists(out)) {
                all.addAll(Files.readAllLines(out, StandardCharsets.UTF_8));
            }
        }
        assertFalse(all.stream().anyMatch(l -> l.startsWith("ERROR")), all.toString());
        Set<String> distinct = new HashSet<>(all);
        assertEquals(all.size(), distinct.size(), "no run was processed by two processes");
        assertEquals(runs, distinct.size(), "every run was processed");
        assertEquals(runs, MySqlSupport.queryLong(db.dataSource(), "SELECT COUNT(*) FROM analysis_run WHERE status = 'COMPLETED'"));
    }

    @Test
    void aProcessKilledWhileHoldingALeaseIsRecoveredByAnotherAfterTheTtl() throws Exception {
        MySqlSupport.Database db = MySqlSupport.newDatabase();
        JdbcAnalysisStore analyses = new JdbcAnalysisStore(db.dataSource());
        long id = analyses.accept(StoreFixtures.pullRequest("killed")).runId();
        Path dir = Files.createTempDirectory("ri-kill-");
        Process worker = launch(db, dir.resolve("hold.log"), "hold", "victim", String.valueOf(id), "4");
        try {
            awaitLine(dir.resolve("hold.log"), "READY", 90);
            assertEquals("RUNNING", analyses.find(id).orElseThrow().status().name());
            DataSourceHolder h = new DataSourceHolder(db);

            // While the victim lives and heartbeats, a recovering instance must leave it alone.
            Thread.sleep(6000);
            assertEquals(0, h.recovery().recover().total(), "a live process's run is never interrupted");
            assertEquals("RUNNING", analyses.find(id).orElseThrow().status().name());

            worker.destroyForcibly(); // kill -9: no shutdown hook, no release
            worker.waitFor(30, TimeUnit.SECONDS);
            assertEquals(1, MySqlSupport.queryLong(db.dataSource(), "SELECT COUNT(*) FROM run_lease"), "the dead process left its lease");

            long end = System.nanoTime() + 60_000_000_000L;
            LeaseRecovery.Result r = h.recovery().recover();
            while (r.total() == 0 && System.nanoTime() < end) {
                Thread.sleep(1000);
                r = h.recovery().recover();
            }
            assertEquals(List.of(id), r.analyses());
            assertEquals("INTERRUPTED", analyses.find(id).orElseThrow().status().name());
            assertEquals(0, h.recovery().recover().total(), "recovery does not repeat");
        } finally {
            worker.destroyForcibly();
        }
    }

    @Test
    void stateWrittenByAProcessSurvivesItsDeathAndIsVisibleToTheNextOne() throws Exception {
        MySqlSupport.Database db = MySqlSupport.newDatabase();
        JdbcAnalysisStore analyses = new JdbcAnalysisStore(db.dataSource());
        for (int i = 0; i < 5; i++) {
            analyses.accept(StoreFixtures.pullRequest("s-" + i));
        }
        Path dir = Files.createTempDirectory("ri-persist-");
        Path out = dir.resolve("out.txt");
        Process p = launch(db, dir.resolve("claim.log"), "claim", "writer", "1", "5", out.toString());
        assertTrue(p.waitFor(120, TimeUnit.SECONDS));
        // This JVM is a different process from the writer.
        assertEquals(5, MySqlSupport.queryLong(db.dataSource(), "SELECT COUNT(*) FROM analysis_run WHERE status = 'COMPLETED'"));
        assertEquals(0, MySqlSupport.queryLong(db.dataSource(), "SELECT COUNT(*) FROM run_lease"), "a clean exit released every lease");
        assertThrows(LeaseLostException.class, () -> analyses.complete(1, StoreFixtures.sampleImpact(),
                new Lease(LeaseKeys.analysis(1), "writer/none", java.time.Instant.now().plusSeconds(60))));
    }

    private static void awaitLine(Path log, String text, int seconds) throws Exception {
        long end = System.nanoTime() + seconds * 1_000_000_000L;
        while (System.nanoTime() < end) {
            if (Files.exists(log) && Files.readString(log, StandardCharsets.UTF_8).contains(text)) {
                return;
            }
            Thread.sleep(300);
        }
        throw new AssertionError("worker never printed " + text + "; log:\n" + (Files.exists(log) ? Files.readString(log) : "(none)"));
    }

    /** A recovering instance in this JVM. */
    private static final class DataSourceHolder {
        private final JdbcAnalysisStore analyses;
        private final JdbcTestImpactStore tia;
        private final JdbcTestExecutionStore executions;
        private final JdbcLeaseStore leases;
        private final LeaseKeeper keeper;

        DataSourceHolder(MySqlSupport.Database db) {
            javax.sql.DataSource ds = db.dataSource();
            analyses = new JdbcAnalysisStore(ds);
            tia = new JdbcTestImpactStore(ds);
            executions = new JdbcTestExecutionStore(ds);
            leases = new JdbcLeaseStore(ds);
            keeper = new LeaseKeeper(leases, "recoverer", Duration.ofSeconds(60), Duration.ofSeconds(20));
        }

        LeaseRecovery recovery() {
            return new LeaseRecovery(analyses, tia, executions, leases, keeper, Duration.ofSeconds(300), Clock.systemUTC(), null);
        }
    }
}
