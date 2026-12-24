package com.repoimpact.ops;

import com.repoimpact.exec.ExecutionStatus;
import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.LeaseKeys;
import com.repoimpact.store.LeaseStore;
import com.repoimpact.store.RetryKind;
import com.repoimpact.store.RetryRecord;
import com.repoimpact.store.RetryState;
import com.repoimpact.store.RetryStore;
import com.repoimpact.store.RunRecord;
import com.repoimpact.store.RunStatus;
import com.repoimpact.store.TestExecutionRun;
import com.repoimpact.store.TestExecutionStore;
import com.repoimpact.store.TestImpactStore;
import com.repoimpact.store.TiaRun;
import com.repoimpact.store.TiaStatus;
import com.repoimpact.store.WorkflowEvent;
import com.repoimpact.store.WorkflowHistory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * The read side of the operations API (Phase 7.5d): per-analysis status, retries and events, the list of active jobs and
 * the workflow health. Plain Java over the stores, so it is tested without Spring; the controllers only translate.
 *
 * <p>Nothing here exposes a secret: errors are the already stored, redacted run errors; retry reasons are a class name
 * and a fixed code; the job list carries no repository or commit; lease owners are opaque instance ids.
 */
public final class OpsService {

    /** Which optional parts of the workflow are switched on, for the health report. */
    public record Components(boolean leases, boolean retries, boolean execution, boolean comments) {
    }

    private final AnalysisStore analyses;
    private final TestImpactStore testImpact;
    private final TestExecutionStore executions;
    private final WorkflowHistory history;
    private final Supplier<Optional<RetryStore>> retries;
    private final Supplier<Optional<LeaseStore>> leases;
    private final OpsSettings settings;
    private final Components components;
    private final Clock clock;
    private final DatabaseMetrics database;

    public OpsService(AnalysisStore analyses, TestImpactStore testImpact, TestExecutionStore executions, WorkflowHistory history,
                      Supplier<Optional<RetryStore>> retries, Supplier<Optional<LeaseStore>> leases, OpsSettings settings,
                      Components components, Clock clock) {
        this.analyses = analyses;
        this.testImpact = testImpact;
        this.executions = executions;
        this.history = history;
        this.retries = retries;
        this.leases = leases;
        this.settings = settings;
        this.components = components;
        this.clock = clock;
        this.database = new DatabaseMetrics(analyses, testImpact, executions, retries, clock);
    }

    // ------------------------------------------------------------------------------------------------ status

    /** @return empty when the analysis does not exist */
    public Optional<Map<String, Object>> status(long id) {
        Optional<RunRecord> found = analyses.find(id);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        RunRecord run = found.get();
        Optional<TiaRun> tia = testImpact.findRun(id);
        Optional<TestExecutionRun> exec = executions.latest(id);

        Map<String, Object> analysis = new LinkedHashMap<>();
        analysis.put("status", run.status().name());
        analysis.put("createdAt", iso(run.createdAt()));
        analysis.put("startedAt", iso(run.startedAt()));
        analysis.put("finishedAt", iso(run.finishedAt()));
        analysis.put("error", run.error());

        Map<String, Object> impact = null;
        if (tia.isPresent()) {
            impact = new LinkedHashMap<>();
            impact.put("status", tia.get().status().name());
            impact.put("startedAt", iso(tia.get().startedAt()));
            impact.put("finishedAt", iso(tia.get().finishedAt()));
        }

        Map<String, Object> execution = null;
        if (exec.isPresent()) {
            execution = new LinkedHashMap<>();
            execution.put("runId", exec.get().id());
            execution.put("status", exec.get().status().name());
            execution.put("queuedAt", iso(exec.get().queuedAt()));
            execution.put("startedAt", iso(exec.get().startedAt()));
            execution.put("finishedAt", iso(exec.get().finishedAt()));
            execution.put("reason", exec.get().reason());
        }

        boolean activeAnalysis = run.status() == RunStatus.PENDING || run.status() == RunStatus.RUNNING;
        boolean activeTia = tia.isPresent() && tia.get().status() == TiaStatus.RUNNING;
        boolean activeExec = exec.isPresent() && (exec.get().status() == ExecutionStatus.QUEUED
                || exec.get().status() == ExecutionStatus.RUNNING);

        Map<String, Object> cancellable = new LinkedHashMap<>();
        cancellable.put("analysis", run.status() == RunStatus.PENDING || hasLiveRetry(RetryKind.ANALYSIS, id));
        cancellable.put("execution", exec.isPresent() && exec.get().status() == ExecutionStatus.QUEUED);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("analysisId", id);
        body.put("repository", run.repository());
        body.put("prNumber", run.prNumber());
        body.put("headCommit", run.headSha());
        body.put("analysis", analysis);
        body.put("testImpact", impact);
        body.put("execution", execution);
        body.put("active", activeAnalysis || activeTia || activeExec);
        body.put("cancellable", cancellable);
        return Optional.of(body);
    }

    private boolean hasLiveRetry(RetryKind kind, long id) {
        try {
            return retries.get().flatMap(s -> s.find(kind, id))
                    .map(r -> r.state() == RetryState.SCHEDULED || r.state() == RetryState.DISPATCHED).orElse(false);
        } catch (RuntimeException e) {
            return false;
        }
    }

    // ----------------------------------------------------------------------------------------------- retries

    /** @return empty when the analysis does not exist; {@code retriesEnabled=false} when the retry store is not configured */
    public Optional<Map<String, Object>> retries(long id) {
        Optional<RunRecord> run = analyses.find(id);
        if (run.isEmpty()) {
            return Optional.empty();
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("analysisId", id);
        Optional<RetryStore> store = retries.get();
        body.put("retriesEnabled", store.isPresent());
        List<Map<String, Object>> rows = new ArrayList<>();
        if (store.isPresent()) {
            for (RetryKind kind : new RetryKind[] {RetryKind.ANALYSIS, RetryKind.TEST_IMPACT, RetryKind.COMMENT}) {
                store.get().find(kind, id).ifPresent(r -> rows.add(describe(r)));
            }
            // an execution has its own run id; its retry record (always NOT_RETRYABLE) is looked up through it
            executions.latest(id).flatMap(e -> store.get().find(RetryKind.EXECUTION, e.id())).ifPresent(r -> rows.add(describe(r)));
        }
        body.put("retries", rows);
        return Optional.of(body);
    }

    static Map<String, Object> describe(RetryRecord r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("kind", r.kind().name());
        m.put("runId", r.runId());
        m.put("state", r.state().name());
        m.put("attempt", r.attempt());
        m.put("maxAttempts", r.maxAttempts());
        m.put("category", r.category().name());
        m.put("reason", r.reason());
        m.put("nextRetryAt", iso(r.nextRetryAt()));
        m.put("createdAt", iso(r.createdAt()));
        m.put("updatedAt", iso(r.updatedAt()));
        return m;
    }

    // ------------------------------------------------------------------------------------------------ events

    /** The status history of an analysis and of everything that follows it, oldest first. Empty when it does not exist. */
    public Optional<Map<String, Object>> events(long id, int limit) {
        if (analyses.find(id).isEmpty()) {
            return Optional.empty();
        }
        int bounded = Math.min(Math.max(limit, 1), 500);
        List<WorkflowEvent> all = new ArrayList<>(history.forAnalysis(id));
        all.sort(Comparator.comparingLong(WorkflowEvent::id));
        List<Map<String, Object>> rows = new ArrayList<>();
        for (WorkflowEvent e : all.subList(0, Math.min(bounded, all.size()))) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", e.id());
            m.put("kind", e.kind().name());
            m.put("runId", e.runId());
            m.put("from", e.fromStatus());
            m.put("to", e.toStatus());
            m.put("reason", e.reason());
            m.put("at", iso(e.at()));
            rows.add(m);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("analysisId", id);
        body.put("total", all.size());
        body.put("events", rows);
        return Optional.of(body);
    }

    // -------------------------------------------------------------------------------------------------- jobs

    /** Thrown for a filter value that is not one of the allowed words. */
    public static final class InvalidFilterException extends RuntimeException {
        public InvalidFilterException(String message) {
            super(message);
        }
    }

    /**
     * Active jobs, oldest first: analyses PENDING or RUNNING, test impact RUNNING, executions QUEUED or RUNNING.
     *
     * @param kind   {@code analysis}, {@code test_impact} or {@code execution}; null for all
     * @param status one of PENDING, RUNNING, QUEUED; null for all
     */
    public Map<String, Object> jobs(String kind, String status, int limit) {
        String k = kind == null || kind.isBlank() ? null : kind.strip().toLowerCase(Locale.ROOT);
        if (k != null && !List.of("analysis", "test_impact", "execution").contains(k)) {
            throw new InvalidFilterException("kind");
        }
        String s = status == null || status.isBlank() ? null : status.strip().toUpperCase(Locale.ROOT);
        if (s != null && !List.of("PENDING", "RUNNING", "QUEUED").contains(s)) {
            throw new InvalidFilterException("status");
        }
        int bounded = Math.min(Math.max(limit, 1), 200);
        Instant now = clock.instant();
        List<Map<String, Object>> rows = new ArrayList<>();
        if (k == null || k.equals("analysis")) {
            for (RunRecord r : analyses.active(bounded)) {
                if (s == null || s.equals(r.status().name())) {
                    rows.add(job("ANALYSIS", r.id(), r.id(), r.status().name(), r.createdAt(), r.startedAt(), now,
                            leaseKey(LeaseKeys.analysis(r.id()))));
                }
            }
        }
        if (k == null || k.equals("test_impact")) {
            for (TiaRun r : testImpact.running(bounded)) {
                if (s == null || s.equals("RUNNING")) {
                    rows.add(job("TEST_IMPACT", r.analysisId(), r.analysisId(), r.status().name(), r.startedAt(), r.startedAt(), now,
                            leaseKey(LeaseKeys.testImpact(r.analysisId()))));
                }
            }
        }
        if (k == null || k.equals("execution")) {
            for (TestExecutionRun r : executions.active(bounded)) {
                if (s == null || s.equals(r.status().name())) {
                    rows.add(job("EXECUTION", r.analysisId(), r.id(), r.status().name(), r.queuedAt(), r.startedAt(), now,
                            leaseKey(LeaseKeys.execution(r.id()))));
                }
            }
        }
        rows.sort(Comparator.comparing((Map<String, Object> m) -> String.valueOf(m.get("createdAt")))
                .thenComparing(m -> String.valueOf(m.get("kind"))));
        List<Map<String, Object>> page = rows.size() > bounded ? rows.subList(0, bounded) : rows;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("count", page.size());
        body.put("jobs", page);
        return body;
    }

    private Map<String, Object> job(String kind, long analysisId, long runId, String status, Instant created, Instant started,
                                    Instant now, String leaseKey) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("kind", kind);
        m.put("analysisId", analysisId);
        m.put("runId", runId);
        m.put("status", status);
        m.put("createdAt", iso(created));
        m.put("startedAt", iso(started));
        m.put("ageSeconds", created == null ? null : Math.max(0, Duration.between(created, now).getSeconds()));
        String owner = null;
        String expires = null;
        try {
            Optional<LeaseStore.Info> info = leases.get().flatMap(l -> l.find(leaseKey));
            if (info.isPresent()) {
                owner = info.get().lease().owner();
                expires = iso(info.get().lease().expiresAt());
            }
        } catch (RuntimeException e) {
            // a lease read problem must not hide the job
        }
        m.put("leaseOwner", owner);
        m.put("leaseExpiresAt", expires);
        return m;
    }

    private static String leaseKey(String key) {
        return key;
    }

    // ------------------------------------------------------------------------------------------------- health

    /** Workflow health. Never throws: a database failure is reported as {@code database: DOWN} and DEGRADED. */
    public Map<String, Object> health() {
        Instant now = clock.instant();
        List<String> reasons = new ArrayList<>();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("checkedAt", iso(now));
        try {
            Map<String, Long> a = analyses.countByStatus();
            Map<String, Long> e = executions.countByStatus();
            Map<String, Object> workflows = new LinkedHashMap<>();
            workflows.put("pendingAnalyses", a.getOrDefault("PENDING", 0L));
            workflows.put("runningAnalyses", a.getOrDefault("RUNNING", 0L));
            workflows.put("queuedExecutions", e.getOrDefault("QUEUED", 0L));
            workflows.put("runningExecutions", e.getOrDefault("RUNNING", 0L));
            double oldest = Math.max(DatabaseMetrics.ageSeconds(now, database.oldestPendingAnalysis()),
                    DatabaseMetrics.ageSeconds(now, database.oldestQueuedExecution()));
            long staleRunning = staleRunning();

            Map<String, Long> r = retries.get().map(RetryStore::countByKindAndState).orElse(Map.of());
            Map<String, Object> retryCounts = new LinkedHashMap<>();
            retryCounts.put("scheduled", sum(r, "/SCHEDULED"));
            retryCounts.put("dispatched", sum(r, "/DISPATCHED"));
            retryCounts.put("exhausted", sum(r, "/EXHAUSTED"));

            body.put("database", "UP");
            body.put("workflows", workflows);
            body.put("oldestPendingAgeSeconds", (long) oldest);
            body.put("runningWithoutLiveLease", staleRunning);
            body.put("retries", retryCounts);
            if (oldest > settings.stalePendingSeconds()) {
                reasons.add("PENDING_TOO_LONG");
            }
            if (staleRunning > 0) {
                reasons.add("RUNNING_WITHOUT_LIVE_LEASE");
            }
        } catch (RuntimeException ex) {
            body.put("database", "DOWN");
            reasons.add("DATABASE_UNAVAILABLE");
        }
        Map<String, String> parts = new LinkedHashMap<>();
        parts.put("leases", components.leases() ? "ENABLED" : "DISABLED");
        parts.put("retries", components.retries() ? "ENABLED" : "DISABLED");
        parts.put("execution", components.execution() ? "ENABLED" : "DISABLED");
        parts.put("comments", components.comments() ? "ENABLED" : "DISABLED");
        body.put("components", parts);
        body.put("status", reasons.isEmpty() ? "OK" : "DEGRADED");
        body.put("degradedReasons", reasons);
        return body;
    }

    /** RUNNING analyses (first 200) whose lease is missing or expired: nobody is working on them and recovery has not run yet. */
    private long staleRunning() {
        Optional<LeaseStore> store = leases.get();
        if (store.isEmpty()) {
            return 0;
        }
        long n = 0;
        for (RunRecord r : analyses.running(200)) {
            Optional<LeaseStore.Info> info = store.get().find(LeaseKeys.analysis(r.id()));
            if (info.isEmpty() || info.get().expired()) {
                n++;
            }
        }
        return n;
    }

    private static long sum(Map<String, Long> counts, String suffix) {
        long n = 0;
        for (Map.Entry<String, Long> e : counts.entrySet()) {
            if (e.getKey().endsWith(suffix)) {
                n += e.getValue();
            }
        }
        return n;
    }

    static String iso(Instant t) {
        return t == null ? null : t.toString();
    }
}
