package com.repoimpact.store;

import com.repoimpact.exec.TestOutcome;

import java.util.List;
import java.util.Optional;

/** Where test execution runs and their per-test results are kept, next to the analysis they belong to. */
public interface TestExecutionStore {

    /**
     * Registers a run atomically. If a QUEUED or RUNNING run of the analysis exists it is returned unchanged
     * ({@code created == false}). Otherwise every earlier run of the analysis becomes SUPERSEDED and the new one is
     * stored.
     */
    EnqueueResult enqueue(NewExecutionRun request);

    Optional<TestExecutionRun> find(long runId);

    /** The newest run of the analysis, whatever its status. */
    Optional<TestExecutionRun> latest(long analysisId);

    /** QUEUED → RUNNING. False (and no change) when the run is not QUEUED, so a run is never started twice. */
    boolean markRunning(long runId);

    /**
     * Cancels a run that is still QUEUED. Returns false when the run does not exist or is in any other status; a run
     * that already started is not stopped here.
     */
    boolean cancel(long runId, String reason);

<<<<<<< HEAD
    /** Fenced {@link #markRunning(long)}: throws {@link LeaseLostException}, writing nothing, when {@code lease} is not valid and owned by the caller. A null lease means no fencing. */
    boolean markRunning(long runId, Lease lease);

    /** Fenced {@link #finish(long, ExecutionFinish, List)}; see {@link #markRunning(long, Lease)}. */
    boolean finish(long runId, ExecutionFinish finish, List<TestExecutionResult> results, Lease lease);

    /** QUEUED and RUNNING runs, oldest first, for lease-based recovery. */
    List<TestExecutionRun> active(int limit);

    /** Moves one QUEUED or RUNNING run to INTERRUPTED. Returns false when it is in any other status. */
    boolean interrupt(long runId, String reason);

=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
    /**
     * Ends an active run and stores its per-test results in one step. False (and no change) when the run is not
     * active: a final status is never overwritten.
     */
    boolean finish(long runId, ExecutionFinish finish, List<TestExecutionResult> results);

    /** Results in the order stored, optionally only one outcome. {@code page} counts from 0. */
    ResultPage results(long runId, TestOutcome outcome, int page, int size);

    /** Startup recovery: every QUEUED or RUNNING run becomes INTERRUPTED. Returns how many were changed. */
    int interruptActive(String reason);
<<<<<<< HEAD

    /** Phase 7.5d: how many runs are in each status (only statuses that occur appear). For operational metrics. */
    java.util.Map<String, Long> countByStatus();
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
}
