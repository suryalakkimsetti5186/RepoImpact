package com.repoimpact.store;

import java.util.List;
import java.util.Optional;

/**
 * Persistent retry state, one record per (kind, run). A record is created or replaced when an attempt fails; delays are
 * stored as a due time, so no thread or transaction waits for a backoff and a restart loses nothing.
 */
public interface RetryStore {

    /**
     * Records the outcome of a failed attempt, replacing any earlier record of the same (kind, run). The decision carries
     * the attempt number (see {@link #attemptsInProgress}). With a lease, the write is refused with
     * {@link LeaseLostException} unless the caller still holds it. The due time is the database time plus
     * {@code delaySeconds}.
     */
    RetryRecord record(RetryKind kind, long runId, RetryDecision decision, Lease lease);

    Optional<RetryRecord> find(RetryKind kind, long runId);

    /**
     * The number of failed attempts that the next failure continues from: the record's attempt when it is DISPATCHED
     * (a retry is in progress), otherwise 0.
     */
    int attemptsInProgress(RetryKind kind, long runId);

    /**
     * Atomically claims retries that are due: SCHEDULED ones whose time has come, and DISPATCHED ones whose claim is older
     * than {@code staleDispatchSeconds} (the claimer died). Each returned record is now DISPATCHED and was claimed by this
     * caller only, even when several instances call at once.
     */
    List<RetryRecord> claimDue(int limit, long staleDispatchSeconds);

    /** DISPATCHED becomes SUCCEEDED. False when there was nothing to mark (a normal first-attempt success). */
    boolean markSucceeded(RetryKind kind, long runId);

    /** SCHEDULED or DISPATCHED becomes CANCELLED with a reason code. False when already finished or absent. */
    boolean cancel(RetryKind kind, long runId, String code);

    /** DISPATCHED goes back to SCHEDULED, due after {@code delaySeconds}, without counting an attempt (nothing ran). */
    boolean reschedule(RetryKind kind, long runId, long delaySeconds);

    /** Refreshes the claim time of a DISPATCHED record whose attempt is still in progress. */
    boolean touch(RetryKind kind, long runId);

    List<RetryRecord> byState(RetryState state, int limit);

    /** Phase 7.5d: retry records per kind and state, for operational metrics. Key is {@code KIND/STATE}. */
    java.util.Map<String, Long> countByKindAndState();
}
