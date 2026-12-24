package com.repoimpact.store;

/**
 * What kind of failure ended an attempt. The category, not the exception, decides whether it is tried again.
 */
public enum FailureCategory {
    /** A temporary network or infrastructure failure (timeouts, resets, DNS, 5xx). Worth trying again. */
    TRANSIENT(true),
    /** An external API said to slow down. Worth trying again later. */
    RATE_LIMITED(true),
    /** Invalid configuration, missing permission, unsupported operation or bad input. Trying again changes nothing. */
    PERMANENT(false),
    /** The host ran out of something temporary (memory, threads, disk, queue room). Worth trying again later. */
    RESOURCE_FAILURE(true),
    /** Not recognised. Not retried unless configured otherwise, because repeating an unknown failure may be harmful. */
    UNKNOWN(false);

    private final boolean retryable;

    FailureCategory(boolean retryable) {
        this.retryable = retryable;
    }

    /** True for categories that are retried by default. UNKNOWN is only retried when explicitly switched on. */
    public boolean retryable() {
        return retryable;
    }
}
