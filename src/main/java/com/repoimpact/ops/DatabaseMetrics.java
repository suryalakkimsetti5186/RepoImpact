package com.repoimpact.ops;

import com.repoimpact.metrics.Family;
import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.RetryStore;
import com.repoimpact.store.RunRecord;
import com.repoimpact.store.RunStatus;
import com.repoimpact.store.TestExecutionRun;
import com.repoimpact.store.TestExecutionStore;
import com.repoimpact.store.TestImpactStore;
import com.repoimpact.exec.ExecutionStatus;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * The metrics that are computed from the database at scrape time (source {@code database}). They survive restarts and
 * are the same on every instance. Labels are fixed vocabularies only (kind, status, state), lower-cased.
 */
public final class DatabaseMetrics {

    private static final int SCAN = 200;

    private final AnalysisStore analyses;
    private final TestImpactStore testImpact;
    private final TestExecutionStore executions;
    private final Supplier<Optional<RetryStore>> retries;
    private final Clock clock;

    public DatabaseMetrics(AnalysisStore analyses, TestImpactStore testImpact, TestExecutionStore executions,
                           Supplier<Optional<RetryStore>> retries, Clock clock) {
        this.analyses = analyses;
        this.testImpact = testImpact;
        this.executions = executions;
        this.retries = retries;
        this.clock = clock;
    }

    /** @throws RuntimeException when the database cannot be read; the caller turns that into an error gauge */
    public List<Family> families() {
        List<Family.Sample> jobs = new ArrayList<>();
        add(jobs, "analysis", analyses.countByStatus());
        add(jobs, "test_impact", testImpact.countByStatus());
        add(jobs, "execution", executions.countByStatus());

        List<Family.Sample> retryRecords = new ArrayList<>();
        Optional<RetryStore> store = retries.get();
        if (store.isPresent()) {
            store.get().countByKindAndState().forEach((k, v) -> {
                String[] parts = k.split("/", 2);
                retryRecords.add(new Family.Sample("", labels("kind", parts[0].toLowerCase(Locale.ROOT),
                        "state", parts[1].toLowerCase(Locale.ROOT)), v));
            });
        }

        Instant now = clock.instant();
        List<Family.Sample> oldest = new ArrayList<>();
        oldest.add(new Family.Sample("", labels("kind", "analysis"), ageSeconds(now, oldestPendingAnalysis())));
        oldest.add(new Family.Sample("", labels("kind", "execution"), ageSeconds(now, oldestQueuedExecution())));

        return List.of(
                new Family("repoimpact_jobs", "gauge", "Jobs per kind and status, counted in the database.", "database", jobs),
                new Family("repoimpact_retry_records", "gauge", "Retry records per kind and state, counted in the database.",
                        "database", retryRecords),
                new Family("repoimpact_oldest_pending_age_seconds", "gauge",
                        "Age of the oldest PENDING analysis or QUEUED execution (among the oldest " + SCAN + " active jobs).",
                        "database", oldest));
    }

    /** Oldest creation time among PENDING analyses, or null. Bounded scan of the active list (oldest first). */
    Instant oldestPendingAnalysis() {
        return analyses.active(SCAN).stream().filter(r -> r.status() == RunStatus.PENDING)
                .map(RunRecord::createdAt).min(Instant::compareTo).orElse(null);
    }

    Instant oldestQueuedExecution() {
        return executions.active(SCAN).stream().filter(r -> r.status() == ExecutionStatus.QUEUED)
                .map(TestExecutionRun::queuedAt).min(Instant::compareTo).orElse(null);
    }

    static double ageSeconds(Instant now, Instant since) {
        return since == null ? 0 : Math.max(0, Duration.between(since, now).getSeconds());
    }

    private static void add(List<Family.Sample> out, String kind, Map<String, Long> counts) {
        counts.forEach((status, n) -> out.add(new Family.Sample("", labels("kind", kind, "status", status.toLowerCase(Locale.ROOT)), n)));
    }

    private static Map<String, String> labels(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put(kv[i], kv[i + 1]);
        }
        return m;
    }
}
