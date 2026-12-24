package com.repoimpact.ops;

import com.repoimpact.exec.ExecutionStatus;
import com.repoimpact.exec.Redactor;
import com.repoimpact.metrics.Metrics;
import com.repoimpact.metrics.MetricsRegistry;
import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.IllegalTransitionException;
import com.repoimpact.store.RetryKind;
import com.repoimpact.store.RunRecord;
import com.repoimpact.store.RunStatus;
import com.repoimpact.store.TestExecutionRun;
import com.repoimpact.store.TestExecutionStore;
import com.repoimpact.workflow.RetryCoordinator;

import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Operator cancellation (7.5d). Only work that has not started can be cancelled: a PENDING analysis and a QUEUED test
 * execution. A RUNNING one is never interrupted and is answered with {@link Outcome#RUNNING} (HTTP 409). A FAILED or
 * INTERRUPTED analysis keeps its status; only its waiting retry is cancelled. The lifecycle rules are untouched: every
 * status change goes through the stores' existing row-locked {@code cancel}, which returns false when a worker won the race.
 * Nothing here throws for an expected situation, and nothing but fixed texts is returned.
 */
public final class CancelService {

    private static final System.Logger LOG = System.getLogger(CancelService.class.getName());
    public static final int MAX_REASON = 200;
    public static final int MAX_ACTOR = 60;

    public enum Outcome {
        CANCELLED(200), ALREADY_CANCELLED(200), RETRY_CANCELLED(200),
        RUNNING(409), NOT_CANCELLABLE(409), NOT_FOUND(404);

        private final int http;

        Outcome(int http) {
            this.http = http;
        }

        public int http() {
            return http;
        }
    }

    /** @param status the status of the workflow after the request (null when nothing exists), as text */
    public record Result(long analysisId, String kind, Long runId, Outcome outcome, String status, String message) {
        public Map<String, Object> toMap() {
            var m = new java.util.LinkedHashMap<String, Object>();
            m.put("analysisId", analysisId);
            m.put("kind", kind);
            m.put("runId", runId);
            m.put("outcome", outcome.name());
            m.put("status", status);
            m.put("message", message);
            return m;
        }
    }

    private final AnalysisStore analyses;
    private final Supplier<Optional<TestExecutionStore>> executions;
    private final Supplier<Optional<RetryCoordinator>> retries;
    private final Redactor redactor;
    private final MetricsRegistry metrics;

    public CancelService(AnalysisStore analyses, Supplier<Optional<TestExecutionStore>> executions,
                         Supplier<Optional<RetryCoordinator>> retries, Redactor redactor, MetricsRegistry metrics) {
        this.analyses = analyses;
        this.executions = executions;
        this.retries = retries;
        this.redactor = redactor == null ? new Redactor() : redactor;
        this.metrics = metrics;
    }

    /** Cancels a pending analysis, or the retry of a failed one. */
    public Result cancelAnalysis(long analysisId, String actor, String reason) {
        String who = actor(actor);
        String why = reason(reason);
        Result result;
        try {
            result = doCancelAnalysis(analysisId, who, why);
        } catch (RuntimeException e) {
            return audit("analysis", who, new Result(analysisId, "ANALYSIS", analysisId, Outcome.NOT_CANCELLABLE, null,
                    "The request could not be completed."), "error:" + e.getClass().getSimpleName());
        }
        return audit("analysis", who, result, null);
    }

    private Result doCancelAnalysis(long id, String who, String why) {
        Optional<RunRecord> found = analyses.find(id);
        if (found.isEmpty()) {
            return new Result(id, "ANALYSIS", null, Outcome.NOT_FOUND, null, "Analysis " + id + " not found");
        }
        RunStatus status = found.get().status();
        switch (status) {
            case CANCELLED:
                return analysisResult(id, Outcome.ALREADY_CANCELLED, RunStatus.CANCELLED, "The analysis was already cancelled.");
            case COMPLETED:
                return analysisResult(id, Outcome.NOT_CANCELLABLE, status, "A completed analysis cannot be cancelled.");
            case RUNNING:
                return analysisResult(id, Outcome.RUNNING, status, "A running analysis cannot be cancelled.");
            case PENDING:
                return cancelPending(id, who, why);
            default: // FAILED, INTERRUPTED
                return cancelRetry(id, status, who);
        }
    }

    private Result cancelPending(long id, String who, String why) {
        boolean cancelled;
        try {
            cancelled = analyses.cancel(id, "by " + who + (why.isEmpty() ? "" : ": " + why));
        } catch (IllegalTransitionException e) {
            cancelled = false;
        }
        if (cancelled) {
            // a retry that was waiting for this run must not start it again
            retries.get().ifPresent(r -> r.cancel(RetryKind.ANALYSIS, id, "WORKFLOW_CANCELLED"));
            return analysisResult(id, Outcome.CANCELLED, RunStatus.CANCELLED, "The analysis was cancelled.");
        }
        // lost a race: report what the run is now
        RunStatus now = analyses.find(id).map(RunRecord::status).orElse(null);
        if (now == RunStatus.CANCELLED) {
            return analysisResult(id, Outcome.ALREADY_CANCELLED, now, "The analysis was already cancelled.");
        }
        if (now == RunStatus.RUNNING) {
            return analysisResult(id, Outcome.RUNNING, now, "A running analysis cannot be cancelled.");
        }
        return analysisResult(id, Outcome.NOT_CANCELLABLE, now, "The analysis can no longer be cancelled.");
    }

    private Result cancelRetry(long id, RunStatus status, String who) {
        Optional<RetryCoordinator> coordinator = retries.get();
        boolean cancelled = coordinator.isPresent()
                && coordinator.get().cancel(RetryKind.ANALYSIS, id, "OPERATOR_CANCELLED");
        if (!cancelled) {
            return analysisResult(id, Outcome.NOT_CANCELLABLE, status, "There is no pending retry to cancel.");
        }
        // The dispatcher may have requeued the run between the claim and this cancellation; then it is PENDING and the
        // dispatcher refuses to start it (it checks the retry row), so cancel the run too so it cannot linger.
        Optional<RunRecord> now = analyses.find(id);
        RunStatus after = now.map(RunRecord::status).orElse(status);
        if (after == RunStatus.PENDING) {
            try {
                if (analyses.cancel(id, "by " + who + ": retry cancelled")) {
                    return analysisResult(id, Outcome.CANCELLED, RunStatus.CANCELLED, "The analysis was cancelled.");
                }
            } catch (IllegalTransitionException ignored) {
                // a worker started it first
            }
            after = analyses.find(id).map(RunRecord::status).orElse(after);
        }
        if (after == RunStatus.RUNNING) {
            return analysisResult(id, Outcome.RUNNING, after, "A running analysis cannot be cancelled.");
        }
        return analysisResult(id, Outcome.RETRY_CANCELLED, after, "The pending retry was cancelled; the run keeps its status.");
    }

    private Result analysisResult(long id, Outcome outcome, RunStatus status, String message) {
        return new Result(id, "ANALYSIS", id, outcome, status == null ? null : status.name(), message);
    }

    /** Cancels a queued test execution. */
    public Result cancelExecution(long analysisId, String actor, String reason) {
        String who = actor(actor);
        String why = reason(reason);
        Result result;
        try {
            result = doCancelExecution(analysisId, who, why);
        } catch (RuntimeException e) {
            return audit("execution", who, new Result(analysisId, "EXECUTION", null, Outcome.NOT_CANCELLABLE, null,
                    "The request could not be completed."), "error:" + e.getClass().getSimpleName());
        }
        return audit("execution", who, result, null);
    }

    private Result doCancelExecution(long analysisId, String who, String why) {
        if (analyses.find(analysisId).isEmpty()) {
            return new Result(analysisId, "EXECUTION", null, Outcome.NOT_FOUND, null, "Analysis " + analysisId + " not found");
        }
        Optional<TestExecutionStore> store = executions.get();
        Optional<TestExecutionRun> latest = store.flatMap(s -> s.latest(analysisId));
        if (latest.isEmpty()) {
            return new Result(analysisId, "EXECUTION", null, Outcome.NOT_FOUND, null,
                    "No test execution has been requested for analysis " + analysisId);
        }
        TestExecutionRun run = latest.get();
        ExecutionStatus status = run.status();
        switch (status) {
            case CANCELLED:
                return execResult(analysisId, run.id(), Outcome.ALREADY_CANCELLED, status, "The test execution was already cancelled.");
            case RUNNING:
                return execResult(analysisId, run.id(), Outcome.RUNNING, status, "A running test execution cannot be cancelled.");
            case QUEUED:
                break;
            default:
                return execResult(analysisId, run.id(), Outcome.NOT_CANCELLABLE, status, "The test execution is already finished.");
        }
        boolean cancelled;
        try {
            cancelled = store.get().cancel(run.id(), "by " + who + (why.isEmpty() ? "" : ": " + why));
        } catch (IllegalTransitionException e) {
            cancelled = false;
        }
        if (cancelled) {
            return execResult(analysisId, run.id(), Outcome.CANCELLED, ExecutionStatus.CANCELLED, "The test execution was cancelled.");
        }
        ExecutionStatus now = store.get().find(run.id()).map(TestExecutionRun::status).orElse(null);
        if (now == ExecutionStatus.CANCELLED) {
            return execResult(analysisId, run.id(), Outcome.ALREADY_CANCELLED, now, "The test execution was already cancelled.");
        }
        if (now == ExecutionStatus.RUNNING) {
            return execResult(analysisId, run.id(), Outcome.RUNNING, now, "A running test execution cannot be cancelled.");
        }
        return execResult(analysisId, run.id(), Outcome.NOT_CANCELLABLE, now, "The test execution can no longer be cancelled.");
    }

    private Result execResult(long analysisId, long runId, Outcome outcome, ExecutionStatus status, String message) {
        return new Result(analysisId, "EXECUTION", runId, outcome, status == null ? null : status.name(), message);
    }

    /** One log line and one counter per request; the log carries only ids, the actor name and fixed words. */
    private Result audit(String kind, String who, Result r, String error) {
        MetricsRegistry.count(metrics, Metrics.CANCEL_REQUESTS, kind,
                error != null ? "error" : r.outcome().name().toLowerCase(java.util.Locale.ROOT));
        LOG.log(System.Logger.Level.INFO, "Cancel request: kind={0} analysis={1} run={2} actor={3} outcome={4}{5}",
                kind, r.analysisId(), r.runId(), who, r.outcome(), error == null ? "" : " (" + error + ")");
        return r;
    }

    /** Letters, digits and . _ @ - only, at most 60 characters. */
    static String actor(String raw) {
        if (raw == null) {
            return "unknown";
        }
        String s = raw.replaceAll("[^A-Za-z0-9._@-]", "");
        if (s.length() > MAX_ACTOR) {
            s = s.substring(0, MAX_ACTOR);
        }
        return s.isEmpty() ? "unknown" : s;
    }

    /** Control characters removed, secrets masked, at most 200 characters; never null. */
    String reason(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.replaceAll("\\p{Cntrl}", " ").trim();
        s = redactor.redact(s);
        if (s.length() > MAX_REASON) {
            s = s.substring(0, MAX_REASON);
        }
        return s;
    }
}
