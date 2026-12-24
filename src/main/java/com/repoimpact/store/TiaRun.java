package com.repoimpact.store;

import com.repoimpact.tia.TestImpactSummary;

import java.time.Instant;

/**
 * State of the test impact analysis of one Phase 4 run.
 *
 * @param headSha the commit that was analysed (always the run's own head commit)
 * @param summary null until the analysis has completed
 */
public record TiaRun(
        long analysisId,
        TiaStatus status,
        String error,
        String headSha,
        TestImpactSummary summary,
        Instant startedAt,
        Instant finishedAt) {
}
