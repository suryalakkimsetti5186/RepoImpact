package com.repoimpact.github;

import com.repoimpact.impact.CommitImpact;
import com.repoimpact.impact.CommitImpactService;
import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.IllegalTransitionException;


/**
 * Runs one analysis: gets the commits, finds the changed methods, finds the methods they affect, and
 * stores the result. Any failure is recorded on the run instead of being thrown, so a bad repository
 * or a missing commit shows up as a FAILED run rather than a lost event.
 */
public class ImpactJob {

    /** How the two commits are turned into a report; replaceable so tests can count or fail it. */
    public interface Analysis {
        CommitImpact analyze(java.nio.file.Path repo, String oldRev, String newRev) throws java.io.IOException;
    }

    private final RepositoryManager repositories;
    private final AnalysisStore store;
    private final Analysis analysis;
    private AfterAnalysis afterAnalysis;

    /** Work that follows a completed run, such as the Phase 5 test impact analysis. */
    public interface AfterAnalysis {
        void run(long runId, RepositoryManager.Prepared prepared);
    }

    public void setAfterAnalysis(AfterAnalysis afterAnalysis) {
        this.afterAnalysis = afterAnalysis;
    }

    public ImpactJob(RepositoryManager repositories, AnalysisStore store) {
        this(repositories, store, new CommitImpactService()::analyze);
    }

    public ImpactJob(RepositoryManager repositories, AnalysisStore store, Analysis analysis) {
        this.repositories = repositories;
        this.store = store;
        this.analysis = analysis;
    }

    public void run(long runId, WebhookEvent event) {
        try {
            store.markRunning(runId);
            RepositoryManager.Prepared prepared = repositories.prepare(event);
            store.recordCompareBase(runId, prepared.compareBaseSha());
            CommitImpact impact = analysis.analyze(prepared.repo(), prepared.compareBaseSha(), prepared.headSha());
            store.complete(runId, impact);
            if (afterAnalysis != null) {
                try {
                    afterAnalysis.run(runId, prepared);
                } catch (RuntimeException followUp) {
                    // the Phase 4 report is already stored; a failing follow-up must not undo it
                    System.err.println("Follow-up of run " + runId + " failed: " + followUp.getMessage());
                }
            }
        } catch (IllegalTransitionException e) {
            // Someone else changed the run first (an operator cancelled it, or recovery marked it interrupted). The
            // stored status is the truth, so nothing is overwritten and nothing is reported as failed.
            System.err.println("Run " + runId + " was not changed: " + e.getMessage());
        } catch (Exception | StackOverflowError e) {
            // Never let an event disappear silently; the run keeps the reason.
            try {
                store.fail(runId, describe(e));
            } catch (RuntimeException storeFailure) {
                System.err.println("Could not record failure of run " + runId + ": " + storeFailure.getMessage());
            }
        }
    }

    private static String describe(Throwable e) {
        String message = e.getMessage();
        return e.getClass().getSimpleName() + (message == null || message.isBlank() ? "" : ": " + message);
    }
}
