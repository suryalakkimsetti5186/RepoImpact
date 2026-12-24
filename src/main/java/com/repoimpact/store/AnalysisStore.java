package com.repoimpact.store;

import com.repoimpact.impact.CommitImpact;

import java.util.List;
import java.util.Optional;

/** Where analysis runs and their impact reports are kept. */
public interface AnalysisStore {

    /**
     * Registers a delivery atomically: the first call for a delivery id creates a PENDING run, any later
     * call (GitHub redelivery, retry after a timeout, a second request racing the first) returns the
     * existing run without creating another.
     */
    /** Registers a delivery. A delivery id that was seen before returns its existing run. */
    AcceptResult accept(RunRequest request);

    /**
     * Like {@link #accept}, and also treats the same logical event (same repository, same pull request or branch, same
     * head commit) arriving under another delivery id as a duplicate: the existing run is returned with
     * {@link AcceptResult#sameEvent()} set. The webhook path uses this one. Runs registered with plain {@code accept}
     * have no event key and are not matched.
     */
    AcceptResult acceptEvent(RunRequest request);

    /** Puts a FAILED or INTERRUPTED run back to PENDING so a redelivery can retry it. No effect in other states. */
    boolean requeue(long runId);

    /**
     * Cancels a run that has not started: PENDING becomes CANCELLED. Returns false when the run does not exist or is
     * in any other status (a cancellation can lose the race against a worker, and that is not an error). A cancelled
     * run is final: it is not retried and a redelivery does not restart it.
     */
    boolean cancel(long runId, String reason);

<<<<<<< HEAD
    /**
     * The same as {@link #markRunning(long)}, written on behalf of a worker that holds {@code lease}. When the lease is
     * no longer valid and owned by the caller, nothing is written and {@link LeaseLostException} is thrown. A null lease
     * means no fencing (the behaviour before Phase 7.5b).
     */
    void markRunning(long runId, Lease lease);

    /** Fenced {@link #complete(long, CommitImpact)}; see {@link #markRunning(long, Lease)}. */
    void complete(long runId, CommitImpact impact, Lease lease);

    /** Fenced {@link #fail(long, String)}; see {@link #markRunning(long, Lease)}. */
    void fail(long runId, String message, Lease lease);

    /** RUNNING analyses, oldest first, for lease-based recovery. */
    List<RunRecord> running(int limit);

    /** Moves one RUNNING analysis to INTERRUPTED. Returns false when it is in any other status (it finished meanwhile). */
    boolean interrupt(long runId, String message);

=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
    void markRunning(long runId);

    void recordCompareBase(long runId, String compareBaseSha);

    /** Stores the report and marks the run COMPLETED, replacing any report left by an earlier attempt. */
    void complete(long runId, CommitImpact impact);

    void fail(long runId, String message);

    Optional<RunRecord> find(long runId);

    Optional<StoredReport> report(long runId);

    /**
     * Runs still PENDING that were created before {@code cutoff}, oldest first. At start-up these are runs that were
     * accepted but never handed to a worker (or whose worker died with the process).
     */
    List<RunRecord> pendingBefore(java.time.Instant cutoff, int limit);

    /**
     * Marks runs that are RUNNING and were started before {@code cutoff} as INTERRUPTED with {@code message}, and returns
     * their ids. A run without a start time counts as stale. Runs in any other state are left alone.
     */
    List<Long> interruptRunningBefore(java.time.Instant cutoff, String message);

    /** Newest runs first; {@code repository} may be null for all repositories. */
    List<RunRecord> recent(String repository, int limit);
<<<<<<< HEAD

    /** Phase 7.5d: how many runs are in each status (only statuses that occur appear). For operational metrics. */
    java.util.Map<String, Long> countByStatus();

    /** Phase 7.5d: PENDING and RUNNING runs, oldest first, at most {@code limit}. For the operations job list. */
    List<RunRecord> active(int limit);
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
}
