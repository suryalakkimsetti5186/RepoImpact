package com.repoimpact.store;

/**
 * What to do about one failure, decided before anything is written. Contains only a category and fixed codes, never the
 * exception message, so it is safe to store and to show.
 *
 * @param attempt      the number of this failed attempt, starting at 1
 * @param maxAttempts  attempts allowed in total, the first one included
 * @param state        SCHEDULED, EXHAUSTED or NOT_RETRYABLE
 * @param delaySeconds seconds until the next attempt (0 unless SCHEDULED)
 * @param code         a fixed code naming the rule that matched, for example NETWORK_TIMEOUT
 * @param source       the simple class name of the exception, or the GitHub failure kind
 */
public record RetryDecision(int attempt, int maxAttempts, FailureCategory category, RetryState state, long delaySeconds,
                            String code, String source) {

    /** A short sentence for the run's error message and logs. */
    public String summary() {
        return switch (state) {
            case SCHEDULED -> category + ", attempt " + attempt + " of " + maxAttempts + ", retry in " + delaySeconds + "s";
            case EXHAUSTED -> category + ", attempts exhausted (" + attempt + " of " + maxAttempts + ")";
            default -> category + ", not retried (" + code + ")";
        };
    }

    /** What is stored in the record's reason column. */
    public String reason() {
        return source + ": " + code;
    }
}
