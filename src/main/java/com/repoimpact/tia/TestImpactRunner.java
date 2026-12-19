package com.repoimpact.tia;

import com.repoimpact.git.ChangedMethod;
import com.repoimpact.git.Git;
import com.repoimpact.github.RepositoryManager;
import com.repoimpact.github.WebhookEvent;
import com.repoimpact.impact.ImpactedMethod;
import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.RunRecord;
import com.repoimpact.store.RunStatus;
import com.repoimpact.store.StoredReport;
import com.repoimpact.store.TestImpactStore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Comparator;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.stream.Stream;

/**
 * Runs the test impact analysis for a completed Phase 4 run: after the run completes, and again on
 * request. It always analyses the run's own head commit, exported from the repository mirror, so a
 * branch that has moved on since cannot change the result.
 */
public class TestImpactRunner {

    /** Analyses one exported head commit. Replaceable so tests can count or fail the work. */
    public interface HeadAnalysis {
        TestImpactReport analyze(Path headDir, Collection<ChangedMethod> changed, Collection<ImpactedMethod> phase4Impacted)
                throws IOException;
    }

    public enum Start {
        STARTED,
        /** An analysis of this run is already in progress; no second one was started. */
        ALREADY_RUNNING,
        NOT_FOUND,
        /** The Phase 4 run has not completed, so there are no changed methods to start from. */
        NOT_READY,
        /** Too many analyses are queued. */
        BUSY
    }

    private final AnalysisStore runs;
    private final TestImpactStore store;
    private final RepositoryManager repositories;
    private final Executor executor;
    private final HeadAnalysis analysis;
    private final Set<Long> inFlight = ConcurrentHashMap.newKeySet();

    public TestImpactRunner(AnalysisStore runs, TestImpactStore store, RepositoryManager repositories, Executor executor) {
        this(runs, store, repositories, executor, new TestImpactAnalyzer()::analyze);
    }

    public TestImpactRunner(AnalysisStore runs, TestImpactStore store, RepositoryManager repositories, Executor executor,
                            HeadAnalysis analysis) {
        this.runs = runs;
        this.store = store;
        this.repositories = repositories;
        this.executor = executor;
        this.analysis = analysis;
    }

    /** Called by the Phase 4 job once the run is COMPLETED; runs on the job's own worker thread. */
    public void afterAnalysis(long runId, RepositoryManager.Prepared prepared) {
        if (inFlight.add(runId)) {
            execute(runId, prepared.repo());
        }
    }

    /** Recalculates the recommendations of a run, in the background. Repeated requests do not start a second analysis. */
    public Start recompute(long runId) {
        Optional<RunRecord> run = runs.find(runId);
        if (run.isEmpty()) {
            return Start.NOT_FOUND;
        }
        if (run.get().status() != RunStatus.COMPLETED) {
            return Start.NOT_READY;
        }
        if (!inFlight.add(runId)) {
            return Start.ALREADY_RUNNING;
        }
        try {
            executor.execute(() -> {
                try {
                    execute(runId, null);
                } catch (RuntimeException e) {
                    inFlight.remove(runId);
                }
            });
        } catch (RejectedExecutionException e) {
            inFlight.remove(runId);
            return Start.BUSY;
        }
        return Start.STARTED;
    }

    private void execute(long runId, Path mirror) {
        RunRecord run = runs.find(runId).orElse(null);
        if (run == null) {
            inFlight.remove(runId);
            return;
        }
        String head = run.headSha();
        Path tmp = null;
        try {
            store.markRunning(runId, head);
            Path repo = mirror != null ? mirror : repositories.prepare(eventOf(run)).repo();
            StoredReport phase4 = runs.report(runId).orElseThrow(() -> new IllegalStateException("Phase 4 report is missing"));
            tmp = Files.createTempDirectory("repoimpact-tia-");
            Git.exportTree(repo, head, tmp);
            TestImpactReport report = analysis.analyze(tmp, phase4.changedMethods(), phase4.affectedMethods());
            store.complete(runId, head, report);
        } catch (Exception | StackOverflowError e) {
            try {
                store.fail(runId, head, e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage()));
            } catch (RuntimeException storeFailure) {
                System.err.println("Could not record failure of test impact analysis " + runId + ": " + storeFailure.getMessage());
            }
        } finally {
            if (tmp != null) {
                deleteQuietly(tmp);
            }
            inFlight.remove(runId);
        }
    }

    /** The event that produced a run, enough to make the repository mirror hold its commits again. */
    private static WebhookEvent eventOf(RunRecord run) {
        return new WebhookEvent(run.kind(), run.repository(), run.branch(), run.baseSha(), run.headSha(), run.prNumber(),
                null, run.deliveryId());
    }

    private static void deleteQuietly(Path dir) {
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        } catch (IOException ignored) {
            // best effort
        }
    }
}
