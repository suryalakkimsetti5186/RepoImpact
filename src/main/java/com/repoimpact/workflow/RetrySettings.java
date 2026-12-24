package com.repoimpact.workflow;

import java.time.Duration;

/**
 * Validated retry configuration. Parsing is strict so a typo stops the application at start-up instead of silently
 * changing how often work is repeated.
 *
 * @param enabled         retries on or off
 * @param maxAttempts     attempts in total, the first one included (1 means "never retry")
 * @param initialDelay    the delay before the second attempt
 * @param maxDelay        the delay never exceeds this, whatever the multiplier
 * @param multiplier      each further delay is the previous one times this
 * @param jitter          0 to 1: a delay is reduced by a random share of up to this fraction, so retries do not synchronise
 * @param retryUnknown    whether UNKNOWN failures are retried (off by default: an unrecognised failure is not repeated)
 * @param sweepInterval   how often due retries are looked for; zero means only once at start-up
 * @param staleDispatch   a retry claimed longer ago than this whose attempt never reported back is claimed again
 */
public record RetrySettings(boolean enabled, int maxAttempts, Duration initialDelay, Duration maxDelay, double multiplier,
                            double jitter, boolean retryUnknown, Duration sweepInterval, Duration staleDispatch) {

    public static RetrySettings defaults() {
        return parse("true", "3", "30", "600", "2.0", "0.2", "false", "15", "300");
    }

    public static RetrySettings parse(String enabled, String maxAttempts, String initialDelaySeconds, String maxDelaySeconds,
                                      String multiplier, String jitter, String retryUnknown, String sweepIntervalSeconds,
                                      String staleDispatchSeconds) {
        boolean on = bool("repoimpact.retry.enabled", enabled);
        int attempts = whole("repoimpact.retry.max-attempts", maxAttempts, 1, 10);
        int initial = whole("repoimpact.retry.initial-delay-seconds", initialDelaySeconds, 1, 3600);
        int max = whole("repoimpact.retry.max-delay-seconds", maxDelaySeconds, initial, 86_400);
        double mult = decimal("repoimpact.retry.multiplier", multiplier, 1.0, 10.0);
        double jit = decimal("repoimpact.retry.jitter", jitter, 0.0, 1.0);
        boolean unknown = bool("repoimpact.retry.retry-unknown", retryUnknown);
        int sweep = whole("repoimpact.retry.sweep-interval-seconds", sweepIntervalSeconds, 0, 3600);
        if (sweep != 0 && sweep < 5) {
            throw new IllegalArgumentException("repoimpact.retry.sweep-interval-seconds must be 0 or at least 5, not " + sweep);
        }
        int stale = whole("repoimpact.retry.stale-dispatch-seconds", staleDispatchSeconds, 30, 86_400);
        return new RetrySettings(on, attempts, Duration.ofSeconds(initial), Duration.ofSeconds(max), mult, jit, unknown,
                Duration.ofSeconds(sweep), Duration.ofSeconds(stale));
    }

    private static boolean bool(String name, String value) {
        if ("true".equals(value)) {
            return true;
        }
        if ("false".equals(value)) {
            return false;
        }
        throw new IllegalArgumentException(name + " must be exactly true or false");
    }

    private static int whole(String name, String value, int min, int max) {
        int n;
        try {
            n = Integer.parseInt(value == null ? "" : value.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " must be a whole number");
        }
        if (n < min || n > max) {
            throw new IllegalArgumentException(name + " must be between " + min + " and " + max + ", not " + n);
        }
        return n;
    }

    private static double decimal(String name, String value, double min, double max) {
        double d;
        try {
            d = Double.parseDouble(value == null ? "" : value.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " must be a number");
        }
        if (Double.isNaN(d) || d < min || d > max) {
            throw new IllegalArgumentException(name + " must be between " + min + " and " + max);
        }
        return d;
    }
}
