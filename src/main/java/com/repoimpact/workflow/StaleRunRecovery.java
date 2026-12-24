package com.repoimpact.workflow;

import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.TestImpactStore;

import java.time.Instant;
import java.util.List;

/**
 * Start-up recovery for work that was RUNNING when the previous process stopped.
 *
 * <p>Analyses and test impact runs are executed by in-process workers, so a RUNNING row that was started before this
 * process booted has no worker any more. Such rows are marked INTERRUPTED. Nothing is rerun here: an INTERRUPTED
 * analysis is retried only when its webhook is delivered again (the same path as a FAILED one), and an INTERRUPTED
 * test impact run is recomputed on request. Rows started at or after boot belong to this process and are never touched.
 * Assumes one application instance per database.
 */
public class StaleRunRecovery {

    public static final String ANALYSIS_MESSAGE =
            "INTERRUPTED: the application stopped while this analysis was running; redeliver the webhook to retry";
    public static final String TIA_MESSAGE =
            "INTERRUPTED: the application stopped while test impact was being computed; recompute to retry";

    /** @param analyses ids of analysis runs marked INTERRUPTED; @param testImpact analysis ids of test impact runs marked INTERRUPTED */
    public record Result(List<Long> analyses, List<Long> testImpact) {
        public int total() {
            return analyses.size() + testImpact.size();
        }
    }

    private final AnalysisStore analyses;
    private final TestImpactStore testImpact;
    private final Instant bootTime;

    public StaleRunRecovery(AnalysisStore analyses, TestImpactStore testImpact, Instant bootTime) {
        this.analyses = analyses;
        this.testImpact = testImpact;
        this.bootTime = bootTime;
    }

    public Result recover() {
        List<Long> a = analyses.interruptRunningBefore(bootTime, ANALYSIS_MESSAGE);
        List<Long> t = testImpact.interruptRunningBefore(bootTime, TIA_MESSAGE);
        return new Result(List.copyOf(a), List.copyOf(t));
    }
}
