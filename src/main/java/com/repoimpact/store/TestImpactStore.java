package com.repoimpact.store;

import com.repoimpact.tia.TestImpactReport;

import java.util.Optional;

/** Where test impact results are kept, next to the Phase 4 run they belong to. */
public interface TestImpactStore {

    Optional<TiaRun> findRun(long analysisId);

    /** Creates or resets the run's state to RUNNING. Earlier results stay readable until {@link #complete}. */
    void markRunning(long analysisId, String headSha);

    /** Replaces every stored result of the analysis with {@code report} in one transaction and marks it COMPLETED. */
    void complete(long analysisId, String headSha, TestImpactReport report);

    void fail(long analysisId, String headSha, String message);

    /**
     * Marks test impact runs that are RUNNING and were started before {@code cutoff} as INTERRUPTED and returns their
     * analysis ids. Stored results of an earlier completed computation stay readable.
     */
    java.util.List<Long> interruptRunningBefore(java.time.Instant cutoff, String message);

    /** The stored results; empty until an analysis has completed. */
    Optional<TestImpactReport> report(long analysisId);
<<<<<<< HEAD

    /** RUNNING test impact runs, oldest first, for lease-based recovery. */
    java.util.List<TiaRun> running(int limit);

    /** Moves one RUNNING run to INTERRUPTED. Returns false when it is in any other status. */
    boolean interrupt(long analysisId, String message);

    /** Phase 7.5d: how many test impact runs are in each status (only statuses that occur appear). */
    java.util.Map<String, Long> countByStatus();
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
}
