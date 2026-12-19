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
}
