package com.repoimpact.workflow;

import com.repoimpact.store.FailureCategory;
import com.repoimpact.store.RetryDecision;
import com.repoimpact.store.RetryKind;
import com.repoimpact.store.RetryState;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;

/**
 * The retry rules, with no I/O: which failures are retried, how long to wait, and when to give up. Randomness is
 * injected so tests are deterministic.
 */
public final class RetryPolicy {

    private final RetrySettings settings;
    private final DoubleSupplier random;

    public RetryPolicy(RetrySettings settings) {
        this(settings, () -> ThreadLocalRandom.current().nextDouble());
    }

    /** @param random supplies numbers in [0, 1) */
    public RetryPolicy(RetrySettings settings, DoubleSupplier random) {
        this.settings = settings;
        this.random = random;
    }

    public RetrySettings settings() {
        return settings;
    }

    /**
     * Seconds to wait after the {@code failedAttempt}-th failed attempt (1 for the first): the initial delay times the
     * multiplier for each earlier retry, capped at the maximum, then reduced by up to the jitter fraction. Never below one
     * second and never above the maximum.
     */
    public long delaySeconds(int failedAttempt) {
        if (failedAttempt < 1) {
            throw new IllegalArgumentException("attempt starts at 1");
        }
        double max = settings.maxDelay().toSeconds();
        double delay = settings.initialDelay().toSeconds();
        for (int i = 1; i < failedAttempt && delay < max; i++) {
            delay *= settings.multiplier();
        }
        delay = Math.min(delay, max);
        double r = Math.min(Math.max(random.getAsDouble(), 0.0), 1.0);
        delay = delay * (1.0 - settings.jitter() * r);
        return Math.max(1, Math.min((long) max, Math.round(delay)));
    }

    /** Whether a category is retried under these settings. */
    public boolean retries(FailureCategory category) {
        return category.retryable() || (category == FailureCategory.UNKNOWN && settings.retryUnknown());
    }

    /**
     * Decides what happens after a failed attempt.
     *
     * @param failedAttempt the number of this failed attempt, starting at 1
     */
    public RetryDecision decide(RetryKind kind, int failedAttempt, FailureClassifier.Classification c) {
        int max = settings.maxAttempts();
        if (kind == RetryKind.EXECUTION) {
            // a test execution may already have produced side effects; it is never repeated automatically
            return new RetryDecision(failedAttempt, max, c.category(), RetryState.NOT_RETRYABLE, 0, "EXECUTIONS_NEVER_RETRIED", c.source());
        }
        if (!settings.enabled()) {
            return new RetryDecision(failedAttempt, max, c.category(), RetryState.NOT_RETRYABLE, 0, "RETRY_DISABLED", c.source());
        }
        if (!retries(c.category())) {
            return new RetryDecision(failedAttempt, max, c.category(), RetryState.NOT_RETRYABLE, 0, c.code(), c.source());
        }
        if (failedAttempt >= max) {
            return new RetryDecision(failedAttempt, max, c.category(), RetryState.EXHAUSTED, 0, c.code(), c.source());
        }
        return new RetryDecision(failedAttempt, max, c.category(), RetryState.SCHEDULED, delaySeconds(failedAttempt), c.code(), c.source());
    }
}
