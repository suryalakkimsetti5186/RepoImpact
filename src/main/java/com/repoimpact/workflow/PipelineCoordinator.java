package com.repoimpact.workflow;

import com.repoimpact.exec.TestExecutionRunner;
import com.repoimpact.github.WebhookEvent;
import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.RunRecord;
import com.repoimpact.store.RunStatus;
import com.repoimpact.store.TestExecutionRun;
import com.repoimpact.store.TestExecutionStore;
import com.repoimpact.store.TestImpactStore;
import com.repoimpact.store.TiaRun;
import com.repoimpact.store.TiaStatus;

import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Connects the finished stages of the pipeline: analysis and test impact are done, so (when allowed) ask the existing
 * execution runner to run the selected tests, and when a result is final hand it to the comment scheduler.
 *
 * <p>It adds no new engine and no new rules. Whether a run may start (execution switched on, fork, push, nothing
 * selected, superseded, queue room) is decided by {@code ExecutionEligibility} inside the runner, which also stores
 * every decline; the coordinator only decides whether to <em>ask</em>.
 *
 * <ul>
 *   <li>It asks only when {@code auto-run-tests} is on. {@code run-tests-on-push} never starts anything by itself; it
 *       only widens what the runner accepts (see {@code TestExecutionRunner#automaticPushes}).</li>
 *   <li>It asks at most once per analysis: any stored execution row, whatever its status (completed, failed, timed out,
 *       interrupted, declined), means the work was attempted and is never requested again. A failed or interrupted
 *       execution is therefore never rerun automatically. A re-request is a manual act.</li>
 *   <li>It never blocks: the runner only queues the work and the comment scheduler only queues the publish.</li>
 *   <li>Every failure is contained and logged; nothing here can undo a stored analysis, test impact or execution result.</li>
 * </ul>
 */
public class PipelineCoordinator {

    /** What the coordinator needs from the execution runner. */
    public interface ExecutionRequester {
        TestExecutionRunner.Requested requestAutomatic(long analysisId, boolean includeOptional);
    }

    public enum Outcome {
        /** {@code auto-run-tests} is off. */
        AUTO_RUN_DISABLED,
        ANALYSIS_NOT_READY,
        TEST_IMPACT_NOT_READY,
        /** An execution row already exists for this analysis, so nothing is requested again. */
        ALREADY_ATTEMPTED,
        /** Another thread is requesting for this analysis right now. */
        REQUEST_IN_PROGRESS,
        /** A run was queued. */
        REQUESTED,
        /** A run of this analysis is already queued or running. */
        ALREADY_ACTIVE,
        /** The runner stored a decline (disabled, fork, push, nothing selected, superseded, queue full). */
        DECLINE_RECORDED,
        /** The runner answered NOT_READY or refused without storing anything. */
        NOT_REQUESTED,
        /** The request itself failed; nothing was stored and nothing was lost. */
        REQUEST_FAILED
    }

    private final WorkflowSettings settings;
    private final AnalysisStore runs;
    private final TestImpactStore testImpact;
    private final TestExecutionStore executions;
    private final ExecutionRequester requester;
    private final CommentScheduler comments;
    private final Consumer<String> log;
    private final Set<Long> requesting = ConcurrentHashMap.newKeySet();

    public PipelineCoordinator(WorkflowSettings settings, AnalysisStore runs, TestImpactStore testImpact,
                               TestExecutionStore executions, ExecutionRequester requester, CommentScheduler comments,
                               Consumer<String> log) {
        this.settings = settings;
        this.runs = runs;
        this.testImpact = testImpact;
        this.executions = executions;
        this.requester = requester;
        this.comments = comments;
        this.log = log == null ? m -> {
        } : log;
    }

    /**
     * Called when the analysis and the test impact stage of a run have both finished (successfully or not). Never throws.
     */
    public Outcome afterImpact(long analysisId) {
        try {
            return handle(analysisId);
        } catch (RuntimeException e) {
            log.accept("Pipeline step of analysis " + analysisId + " failed (" + e.getClass().getSimpleName() + ")");
            return Outcome.REQUEST_FAILED;
        }
    }

    /** Called for every execution run that reached a final status, including stored declines. Never throws. */
    public void executionFinished(TestExecutionRun run) {
        try {
            scheduleComment(run.analysisId());
        } catch (RuntimeException e) {
            log.accept("Comment scheduling after execution " + run.id() + " failed (" + e.getClass().getSimpleName() + ")");
        }
    }

    private Outcome handle(long analysisId) {
        Optional<RunRecord> found = runs.find(analysisId);
        if (found.isEmpty() || found.get().status() != RunStatus.COMPLETED) {
            return Outcome.ANALYSIS_NOT_READY;
        }
        if (!testImpactReady(analysisId, found.get())) {
            return Outcome.TEST_IMPACT_NOT_READY;
        }
        if (!settings.autoRunTests()) {
            // nothing will be executed, so the analysis and test impact result is what there is to report
            scheduleComment(analysisId);
            return Outcome.AUTO_RUN_DISABLED;
        }
        if (executions.latest(analysisId).isPresent()) {
            return Outcome.ALREADY_ATTEMPTED;
        }
        if (!requesting.add(analysisId)) {
            return Outcome.REQUEST_IN_PROGRESS;
        }
        try {
            if (executions.latest(analysisId).isPresent()) { // another thread finished while we were checking in
                return Outcome.ALREADY_ATTEMPTED;
            }
            TestExecutionRunner.Requested requested;
            try {
                requested = requester.requestAutomatic(analysisId, false);
            } catch (RuntimeException e) {
                log.accept("Execution request of analysis " + analysisId + " failed (" + e.getClass().getSimpleName() + ")");
                return Outcome.REQUEST_FAILED;
            }
            return switch (requested.start()) {
                case STARTED -> {
                    scheduleComment(analysisId); // the queued report; the final one follows when the run finishes
                    yield Outcome.REQUESTED;
                }
                case EXISTING -> Outcome.ALREADY_ACTIVE;
                case RECORDED -> Outcome.DECLINE_RECORDED; // the finished hook has already scheduled the comment
                default -> Outcome.NOT_REQUESTED;
            };
        } finally {
            requesting.remove(analysisId);
        }
    }

    /** True when the analysis is completed and its test impact result is complete for the analysed commit. */
    public boolean impactReady(long analysisId) {
        Optional<RunRecord> run = runs.find(analysisId);
        return run.isPresent() && run.get().status() == RunStatus.COMPLETED && testImpactReady(analysisId, run.get());
    }

    private boolean testImpactReady(long analysisId, RunRecord run) {
        Optional<TiaRun> tia = testImpact.findRun(analysisId);
        return tia.isPresent() && tia.get().status() == TiaStatus.COMPLETED
                && run.headSha().equals(tia.get().headSha());
    }

    private void scheduleComment(long analysisId) {
        Optional<RunRecord> run = runs.find(analysisId);
        if (run.isPresent() && run.get().kind() == WebhookEvent.Kind.PULL_REQUEST && run.get().prNumber() != null) {
            comments.schedule(analysisId);
        }
    }
}
