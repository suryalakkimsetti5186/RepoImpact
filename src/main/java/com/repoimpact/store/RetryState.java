package com.repoimpact.store;

public enum RetryState {
    /** Waiting for {@code next_retry_at}. */
    SCHEDULED,
    /** Claimed by one instance, which is starting the next attempt. */
    DISPATCHED,
    /** The attempt that followed a retry succeeded. */
    SUCCEEDED,
    /** The failure was retryable but the attempt limit was reached. */
    EXHAUSTED,
    /** The failure is not retried (permanent, unknown, retries switched off, or an execution). */
    NOT_RETRYABLE,
    /** The workflow was cancelled, superseded or disappeared before the retry started. */
    CANCELLED;

    public boolean terminal() {
        return this != SCHEDULED && this != DISPATCHED;
    }
}
