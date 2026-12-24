package com.repoimpact.it;

import com.mysql.cj.jdbc.MysqlDataSource;
import com.repoimpact.store.JdbcAnalysisStore;
import com.repoimpact.store.JdbcLeaseStore;
import com.repoimpact.store.LeaseKeys;
import com.repoimpact.store.StoreFixtures;
import com.repoimpact.workflow.LeaseKeeper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.Optional;

/**
 * A minimal worker that runs as its own operating system process, for the multi-process integration tests. It uses the
 * production stores and LeaseKeeper against the MySQL it is given.
 *
 * <pre>
 *   claim JDBC_URL USER PASSWORD INSTANCE FROM_ID TO_ID RESULT_FILE   claims and completes runs, one line per run won
 *   hold  JDBC_URL USER PASSWORD INSTANCE RUN_ID TTL_SECONDS          starts a run, prints READY, keeps its lease until killed
 * </pre>
 */
public final class WorkerProcess {

    private WorkerProcess() {
    }

    public static void main(String[] a) throws Exception {
        MysqlDataSource ds = new MysqlDataSource();
        ds.setURL(a[1]);
        ds.setUser(a[2]);
        ds.setPassword(a[3]);
        String instance = a[4];
        JdbcLeaseStore leases = new JdbcLeaseStore(ds);
        JdbcAnalysisStore analyses = new JdbcAnalysisStore(ds);
        switch (a[0]) {
            case "claim" -> {
                long from = Long.parseLong(a[5]);
                long to = Long.parseLong(a[6]);
                Path out = Path.of(a[7]);
                try (LeaseKeeper keeper = new LeaseKeeper(leases, instance, Duration.ofSeconds(60), Duration.ofSeconds(10))) {
                    for (long id = from; id <= to; id++) {
                        Optional<LeaseKeeper.Held> held = keeper.acquire(LeaseKeys.analysis(id));
                        if (held.isEmpty()) {
                            continue;
                        }
                        try (LeaseKeeper.Held h = held.get()) {
                            try {
                                analyses.markRunning(id, h.lease());
                            } catch (com.repoimpact.store.IllegalTransitionException alreadyDone) {
                                continue; // another process finished this run and released its lease first
                            }
                            analyses.complete(id, StoreFixtures.sampleImpact(), h.lease());
                            Files.writeString(out, id + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE,
                                    StandardOpenOption.APPEND);
                        } catch (RuntimeException e) {
                            Files.writeString(out, "ERROR " + id + " " + e.getClass().getSimpleName() + "\n",
                                    StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                        }
                    }
                }
                System.out.println("DONE");
            }
            case "hold" -> {
                long id = Long.parseLong(a[5]);
                LeaseKeeper keeper = new LeaseKeeper(leases, instance, Duration.ofSeconds(Long.parseLong(a[6])), Duration.ofSeconds(1));
                LeaseKeeper.Held held = keeper.acquire(LeaseKeys.analysis(id)).orElseThrow();
                analyses.markRunning(id, held.lease());
                keeper.start();
                System.out.println("READY");
                System.out.flush();
                Thread.sleep(Long.MAX_VALUE);
            }
            default -> throw new IllegalArgumentException("unknown mode " + a[0]);
        }
    }
}
