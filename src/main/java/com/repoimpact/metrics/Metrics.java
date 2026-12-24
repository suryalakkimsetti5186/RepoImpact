package com.repoimpact.metrics;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The catalog of in-memory metrics (Phase 7.5d). Label names and meanings are fixed here, so a worker cannot invent a
 * label. The values of every label come from a small fixed vocabulary (kinds, statuses, categories, outcomes).
 */
public final class Metrics {

    public record Def(String name, String help, String... labels) {
    }

    // jobs
    public static final String JOBS_SUBMITTED = "repoimpact_jobs_submitted_total";
    public static final String JOBS_FINISHED = "repoimpact_jobs_finished_total";
    public static final String JOB_DURATION = "repoimpact_job_duration_seconds";
    public static final String JOB_QUEUE_WAIT = "repoimpact_job_queue_wait_seconds";
    // retries
    public static final String RETRIES_SCHEDULED = "repoimpact_retries_scheduled_total";
    public static final String RETRIES_DISPATCHED = "repoimpact_retries_dispatched_total";
    public static final String RETRIES_SUCCEEDED = "repoimpact_retries_succeeded_total";
    public static final String RETRIES_EXHAUSTED = "repoimpact_retries_exhausted_total";
    public static final String RETRIES_NOT_RETRYABLE = "repoimpact_retries_not_retryable_total";
    // leases and recovery
    public static final String LEASE_ACQUIRE_FAILURES = "repoimpact_lease_acquire_failures_total";
    public static final String LEASE_LOST = "repoimpact_lease_lost_total";
    public static final String RECOVERY_OPERATIONS = "repoimpact_recovery_operations_total";
    // cancellation
    public static final String CANCEL_REQUESTS = "repoimpact_cancel_requests_total";
    // the registry's own bookkeeping
    public static final String DROPPED = "repoimpact_metrics_dropped_total";

    public static final Map<String, Def> COUNTERS = new LinkedHashMap<>();
    public static final Map<String, Def> HISTOGRAMS = new LinkedHashMap<>();

    static {
        counter(JOBS_SUBMITTED, "Jobs accepted into the workflow by this instance.", "kind");
        counter(JOBS_FINISHED, "Jobs that reached a final status through this instance.", "kind", "status");
        counter(RETRIES_SCHEDULED, "Retries scheduled after a failure.", "kind", "category");
        counter(RETRIES_DISPATCHED, "Due retries started by this instance.", "kind");
        counter(RETRIES_SUCCEEDED, "Retried work that then succeeded.", "kind");
        counter(RETRIES_EXHAUSTED, "Retries that used every allowed attempt.", "kind");
        counter(RETRIES_NOT_RETRYABLE, "Failures that were not retried.", "kind", "category");
        counter(LEASE_ACQUIRE_FAILURES, "Leases this instance could not take.", "kind", "reason");
        counter(LEASE_LOST, "Leases this instance lost while working.", "kind");
        counter(RECOVERY_OPERATIONS, "Runs examined by lease recovery.", "kind", "result");
        counter(CANCEL_REQUESTS, "Cancellation requests by outcome.", "kind", "outcome");
        histogram(JOB_DURATION, "Time from start to a final status, in seconds.", "kind", "status");
        histogram(JOB_QUEUE_WAIT, "Time from creation (queueing) to start, in seconds.", "kind");
    }

    private Metrics() {
    }

    private static void counter(String name, String help, String... labels) {
        COUNTERS.put(name, new Def(name, help, labels));
    }

    private static void histogram(String name, String help, String... labels) {
        HISTOGRAMS.put(name, new Def(name, help, labels));
    }
}
