package com.repoimpact.ops;

/**
 * Phase 7.5d operations settings, validated strictly at start-up like the retry and lease settings.
 *
 * @param metricsEnabled      whether the metrics endpoints answer (otherwise 404)
 * @param stalePendingSeconds a PENDING or QUEUED job older than this makes the health status DEGRADED
 */
public record OpsSettings(boolean metricsEnabled, long stalePendingSeconds) {

    public static OpsSettings defaults() {
        return new OpsSettings(true, 900);
    }

    public static OpsSettings parse(String metricsEnabled, String stalePendingSeconds) {
        return new OpsSettings(bool("repoimpact.ops.metrics.enabled", metricsEnabled),
                number("repoimpact.ops.health.stale-pending-seconds", stalePendingSeconds, 30, 86_400));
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

    private static long number(String name, String value, long min, long max) {
        long n;
        try {
            n = Long.parseLong(value == null ? "" : value.strip());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " must be a whole number between " + min + " and " + max);
        }
        if (n < min || n > max) {
            throw new IllegalArgumentException(name + " must be between " + min + " and " + max);
        }
        return n;
    }
}
