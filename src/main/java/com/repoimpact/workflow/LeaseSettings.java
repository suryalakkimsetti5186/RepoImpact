package com.repoimpact.workflow;

import java.time.Duration;

/**
 * Settings of the lease mechanism (Phase 7.5b), validated once at start-up so a bad value stops the application instead of
 * silently weakening recovery.
 *
 * @param enabled         false falls back to the single-instance behaviour of Phase 7.4 (everything RUNNING at boot is
 *                        interrupted); only safe with one application instance per database
 * @param ttl             how long a lease is valid without a heartbeat
 * @param heartbeat       how often a worker renews its leases; at most a third of the ttl, so two missed beats are survived
 * @param orphanGrace     a RUNNING or QUEUED run with no lease at all (started by a version older than 7.5b) is interrupted
 *                        only after this long; at least the ttl
 * @param recoveryInterval how often the periodic recovery pass runs; zero means only once at start-up
 * @param instanceId      names this application instance in leases; generated when blank
 */
public record LeaseSettings(boolean enabled, Duration ttl, Duration heartbeat, Duration orphanGrace,
                            Duration recoveryInterval, String instanceId) {

    public static LeaseSettings parse(String enabled, String ttlSeconds, String heartbeatSeconds, String orphanGraceSeconds,
                                      String recoveryIntervalSeconds, String instanceId) {
        boolean on = bool("repoimpact.lease.enabled", enabled);
        Duration ttl = seconds("repoimpact.lease.ttl-seconds", ttlSeconds);
        Duration beat = seconds("repoimpact.lease.heartbeat-seconds", heartbeatSeconds);
        Duration grace = seconds("repoimpact.lease.orphan-grace-seconds", orphanGraceSeconds);
        Duration sweep = seconds("repoimpact.lease.recovery-interval-seconds", recoveryIntervalSeconds);
        if (ttl.compareTo(Duration.ofSeconds(3)) < 0 || ttl.compareTo(Duration.ofHours(1)) > 0) {
            throw new IllegalArgumentException("repoimpact.lease.ttl-seconds must be between 3 and 3600, not " + ttl.toSeconds());
        }
        if (beat.isZero() || beat.multipliedBy(3).compareTo(ttl) > 0) {
            throw new IllegalArgumentException("repoimpact.lease.heartbeat-seconds must be at least 1 and at most a third of "
                    + "repoimpact.lease.ttl-seconds (" + ttl.toSeconds() + "), not " + beat.toSeconds());
        }
        if (grace.compareTo(ttl) < 0) {
            throw new IllegalArgumentException("repoimpact.lease.orphan-grace-seconds must be at least repoimpact.lease.ttl-seconds ("
                    + ttl.toSeconds() + "), not " + grace.toSeconds());
        }
        if (!sweep.isZero() && sweep.compareTo(Duration.ofSeconds(5)) < 0) {
            throw new IllegalArgumentException("repoimpact.lease.recovery-interval-seconds must be 0 (start-up only) or at least 5, not "
                    + sweep.toSeconds());
        }
        String id = instanceId == null ? "" : instanceId.strip();
        if (id.length() > 60 || !id.matches("[A-Za-z0-9._-]*")) {
            throw new IllegalArgumentException("repoimpact.instance-id may only contain letters, digits, '.', '_' and '-' "
                    + "and at most 60 characters");
        }
        return new LeaseSettings(on, ttl, beat, grace, sweep, id);
    }

    private static boolean bool(String name, String value) {
        String v = value == null ? "" : value.strip();
        if (v.equals("true")) {
            return true;
        }
        if (v.equals("false")) {
            return false;
        }
        throw new IllegalArgumentException(name + " must be true or false, not '" + v + "'");
    }

    private static Duration seconds(String name, String value) {
        try {
            long n = Long.parseLong(value == null ? "" : value.strip());
            if (n < 0) {
                throw new IllegalArgumentException(name + " must not be negative");
            }
            return Duration.ofSeconds(n);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " must be a whole number of seconds, not '" + value + "'");
        }
    }
}
