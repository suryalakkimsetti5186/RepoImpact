package com.repoimpact.workflow;

import com.repoimpact.metrics.Metrics;
import com.repoimpact.metrics.MetricsRegistry;
import com.repoimpact.pr.GitHubApiException;
import com.repoimpact.store.Lease;
import com.repoimpact.store.LeaseLostException;
import com.repoimpact.store.RetryDecision;
import com.repoimpact.store.RetryKind;
import com.repoimpact.store.RetryRecord;
import com.repoimpact.store.RetryStore;

import java.util.Optional;

/**
 * What the workers call when an attempt fails or succeeds: classify, decide, persist. It is split into {@link #plan}, which
 * only decides and writes nothing, and {@link #commit}, which stores the decision, so a worker can put the summary into the
 * run's error message before it writes the failure (and write both under its lease). Store problems never turn into a new
 * failure of the work: a retry record that cannot be written means the failure simply stays final, as it was before 7.5c.
 */
public final class RetryCoordinator {

    private static final System.Logger LOG = System.getLogger(RetryCoordinator.class.getName());

    private final RetryStore store;
    private final RetryPolicy policy;
    private final FailureClassifier classifier;
    private volatile MetricsRegistry metrics;

    public RetryCoordinator(RetryStore store, RetryPolicy policy, FailureClassifier classifier) {
        this.store = store;
        this.policy = policy;
        this.classifier = classifier;
    }

    /** Optional per-instance counters; without a registry nothing is counted. */
    public void setMetrics(MetricsRegistry metrics) {
        this.metrics = metrics;
    }

    private static String lower(Object o) {
        return String.valueOf(o).toLowerCase(java.util.Locale.ROOT);
    }

    private void countDecision(RetryKind kind, RetryDecision d) {
        MetricsRegistry m = metrics;
        if (m == null) {
            return;
        }
        switch (d.state()) {
            case SCHEDULED -> MetricsRegistry.count(m, Metrics.RETRIES_SCHEDULED, lower(kind), lower(d.category()));
            case EXHAUSTED -> MetricsRegistry.count(m, Metrics.RETRIES_EXHAUSTED, lower(kind));
            default -> MetricsRegistry.count(m, Metrics.RETRIES_NOT_RETRYABLE, lower(kind), lower(d.category()));
        }
    }

    public RetryPolicy policy() {
        return policy;
    }

    public RetryStore store() {
        return store;
    }

    /** Decides what happens after {@code failure}. The attempt number continues from a retry that is in progress. */
    public RetryDecision plan(RetryKind kind, long runId, Throwable failure) {
        return policy.decide(kind, nextAttempt(kind, runId), classifier.classify(failure));
    }

    /** Decides after a GitHub client failure of the given kind. */
    public RetryDecision plan(RetryKind kind, long runId, GitHubApiException.Kind github) {
        return policy.decide(kind, nextAttempt(kind, runId), classifier.classify(github));
    }

    private int nextAttempt(RetryKind kind, long runId) {
        try {
            return store.attemptsInProgress(kind, runId) + 1;
        } catch (RuntimeException e) {
            return 1;
        }
    }

    /**
     * Stores a decision. With a lease the write is fenced: a worker that lost its lease schedules nothing
     * ({@link LeaseLostException} is thrown to the caller, which already treats it as "stop"). Any other store failure is
     * logged by class only and reported as empty.
     */
    public Optional<RetryRecord> commit(RetryKind kind, long runId, RetryDecision decision, Lease lease) {
        try {
            RetryRecord record = store.record(kind, runId, decision, lease);
            LOG.log(System.Logger.Level.INFO, "Retry state of {0} {1}: {2}", kind, runId, decision.summary());
            countDecision(kind, decision);
            return Optional.of(record);
        } catch (LeaseLostException e) {
            throw e;
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "Could not store the retry state of {0} {1}: {2}", kind, runId,
                    e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    /** An attempt succeeded: a retry in progress for it is marked SUCCEEDED. Does nothing for a first-attempt success. */
    public void succeeded(RetryKind kind, long runId) {
        try {
            if (store.markSucceeded(kind, runId)) {
                MetricsRegistry.count(metrics, Metrics.RETRIES_SUCCEEDED, lower(kind));
            }
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "Could not mark the retry of {0} {1} as succeeded: {2}", kind, runId,
                    e.getClass().getSimpleName());
        }
    }

    /** The workflow was cancelled: any waiting retry for it is cancelled and will not start. */
    public boolean cancel(RetryKind kind, long runId, String code) {
        try {
            return store.cancel(kind, runId, code);
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "Could not cancel the retry of {0} {1}: {2}", kind, runId, e.getClass().getSimpleName());
            return false;
        }
    }
}
