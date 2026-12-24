package com.repoimpact.exec;

import com.repoimpact.git.Git;
<<<<<<< HEAD
import com.repoimpact.metrics.Metrics;
import com.repoimpact.metrics.MetricsRegistry;
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
import com.repoimpact.github.RepositoryManager;
import com.repoimpact.github.WebhookEvent;
import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.EnqueueResult;
import com.repoimpact.store.ExecutionFinish;
<<<<<<< HEAD
import com.repoimpact.store.LeaseKeys;
import com.repoimpact.store.LeaseLostException;
import com.repoimpact.store.RetryKind;
import com.repoimpact.workflow.LeaseKeeper;
import com.repoimpact.workflow.RetryCoordinator;
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
import com.repoimpact.store.NewExecutionRun;
import com.repoimpact.store.RunRecord;
import com.repoimpact.store.RunStatus;
import com.repoimpact.store.TestExecutionResult;
import com.repoimpact.store.TestExecutionRun;
import com.repoimpact.store.TestExecutionStore;
import com.repoimpact.store.TestImpactStore;
import com.repoimpact.store.TiaRun;
import com.repoimpact.store.TiaStatus;
import com.repoimpact.tia.TestImpactReport;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Runs the tests Phase 5 selected, against the exact commit that was analysed, inside an {@link ExecutionSandbox}.
 *
 * <ul>
 *   <li>Execution is off unless {@code enabled}; while off, a request is recorded as {@code NOT_EXECUTED /
 *       EXECUTION_DISABLED} and the engine (sandbox and planner) is never created.</li>
 *   <li>Repository code never runs in this JVM or as its child process: the only way tests run is through the sandbox.</li>
 *   <li>One active run per analysis; a second request returns the active run. A bounded number of runs may be
 *       waiting; beyond that a request is answered BUSY and nothing is stored.</li>
 *   <li>Every run that was queued ends in a final status: whatever goes wrong becomes FAILED (or INTERRUPTED), and runs
 *       left active by a crash are marked INTERRUPTED at start-up.</li>
 * </ul>
 */
public class TestExecutionRunner {

    private static final System.Logger LOG = System.getLogger(TestExecutionRunner.class.getName());
    private static final int MAX_ERROR_CHARS = 8000;
    private static final int MAX_NOTES = 20;

    /** Writes the files of the run's exact head commit (and nothing else) into {@code target}. */
    public interface SourceExporter {
        void export(RunRecord run, Path target) throws IOException;
    }

    /**
     * The repository that holds a pull request's head branch. Phase 4 events do not carry it yet, so the default is
     * "unknown", which is treated as a possible fork and is not executed.
     */
    public interface HeadRepositoryResolver {
        Optional<String> headRepository(RunRecord run);
    }

    /** What is needed to really run something. Built only when execution is enabled. */
    public record Engine(ExecutionSandbox sandbox, ExecutionPlanner planner) {
    }

    public enum Start {
        NOT_FOUND,
        /** The analysis, or its test impact result, is not complete, or the test impact result is for another commit. */
        NOT_READY,
        STARTED,
        /** A run of this analysis is already queued or running; it is returned instead of creating another. */
        EXISTING,
        /** Decided without executing anything (disabled, fork policy, nothing selected); a NOT_EXECUTED run was stored. */
        RECORDED,
        /** Too many runs are waiting. Nothing was stored. */
        BUSY
    }

    public record Requested(Start start, TestExecutionRun run, String message) {
    }

    private final AnalysisStore runs;
    private final TestImpactStore tia;
    private final TestExecutionStore store;
    private final Executor executor;
    private final boolean enabled;
    private final Supplier<Engine> engine;
    private final SourceExporter exporter;
    private final HeadRepositoryResolver heads;
    private final Redactor redactor;
    private final Semaphore permits;
    private final Path tempRoot;
    private volatile boolean automaticPushes = false;
    private volatile java.util.function.Predicate<RunRecord> supersession = r -> false;
    private volatile Consumer<TestExecutionRun> onFinished = run -> {
    };

    /**
     * @param maxPending runs that may be queued or running at once (across all analyses)
     * @param engine     called only when {@code enabled} and a run really starts, so a disabled system never builds a sandbox
     * @param tempRoot   where exported trees are created; null for the system temp folder
     */
    public TestExecutionRunner(AnalysisStore runs, TestImpactStore tia, TestExecutionStore store, Executor executor,
                               boolean enabled, Supplier<Engine> engine, SourceExporter exporter,
                               HeadRepositoryResolver heads, Redactor redactor, int maxPending, Path tempRoot) {
        this.runs = runs;
        this.tia = tia;
        this.store = store;
        this.executor = executor;
        this.enabled = enabled;
        this.engine = engine;
        this.exporter = exporter;
        this.heads = heads;
        this.redactor = redactor;
        this.permits = new Semaphore(Math.max(1, maxPending));
        this.tempRoot = tempRoot;
    }

    /**
     * Registers a hook that is called once for every run that reaches a final status (completed, failed, timed out,
     * not executed, ...). Phase 7.3 only provides the hook; nothing is connected to it yet. A failing hook never
     * affects the run: its exception is logged by class name only and dropped.
     */
    public void onFinished(Consumer<TestExecutionRun> hook) {
        this.onFinished = hook == null ? run -> {
        } : hook;
    }

<<<<<<< HEAD
    private volatile LeaseKeeper leases;
    private volatile RetryCoordinator retries;

    /**
     * Turns on failure classification for executions. It only records the category of an aborted run: a test execution may
     * already have produced side effects, so it is never retried automatically, whatever the category.
     */
    public void setRetries(RetryCoordinator retries) {
        this.retries = retries;
    }

    private volatile MetricsRegistry metrics;

    /** Optional per-instance counters; without a registry nothing is counted. */
    public void setMetrics(MetricsRegistry metrics) {
        this.metrics = metrics;
    }

    private void recordClassification(long id, Throwable failure, LeaseKeeper.Held held) {
        RetryCoordinator coordinator = retries;
        if (coordinator == null) {
            return;
        }
        try {
            coordinator.commit(RetryKind.EXECUTION, id, coordinator.plan(RetryKind.EXECUTION, id, failure),
                    held == null ? null : held.lease());
        } catch (RuntimeException ignored) {
            // classification is for observability only; it must never change how the run ends
        }
    }

    /**
     * Turns on database leases. A run takes its lease when it is queued and keeps it (renewed by the keeper) until it
     * ends; every write of the run is refused once the lease is lost, so a worker that another instance has replaced
     * can never overwrite the recovered run. A container that is already running is not killed on lease loss; its
     * result is simply discarded.
     */
    public void setLeases(LeaseKeeper leases) {
        this.leases = leases;
    }

=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
    private void notifyFinished(long runId) {
        try {
            store.find(runId).filter(r -> !r.status().isActive()).ifPresent(onFinished);
        } catch (RuntimeException | StackOverflowError e) {
            LOG.log(System.Logger.Level.WARNING, "An after-run hook of test execution {0} failed: {1}", runId, e.getClass().getSimpleName());
        }
    }

    /** The production exporter: refreshes the mirror, then writes exactly the run's head commit. */
    public static SourceExporter mirrorExporter(RepositoryManager repositories) {
        return (run, target) -> {
            WebhookEvent event = new WebhookEvent(run.kind(), run.repository(), run.branch(), run.baseSha(), run.headSha(),
                    run.prNumber(), null, run.deliveryId());
            Git.exportTree(repositories.prepare(event).repo(), run.headSha(), target);
        };
    }

    /**
     * Sets the check that is made just before a run's sandbox starts (and, for automatic requests, when the run is
     * requested): when it says the analysis has been superseded, the run ends as NOT_EXECUTED with
     * SUPERSEDED_BY_NEWER_ANALYSIS. A container that is already running is not cancelled. The default never supersedes.
     */
    public void supersededWhen(java.util.function.Predicate<RunRecord> check) {
        this.supersession = check == null ? r -> false : check;
    }

    /**
     * Whether automatic requests may execute tests of push events. Off by default, so an automatic request for a push
     * is stored as PUSH_EXECUTION_DISABLED. Manual requests are not affected.
     */
    public void automaticPushes(boolean allowed) {
        this.automaticPushes = allowed;
    }

    public boolean enabled() {
        return enabled;
    }

    // ------------------------------------------------------------------ requests

    /** Who is asking: a person (a refused request is simply retried) or the automatic workflow (every refusal is stored). */
    private enum Mode { MANUAL, AUTOMATIC }

    public Requested request(long analysisId, boolean includeOptional) {
        return request(analysisId, includeOptional, Mode.MANUAL);
    }

    /**
     * Like {@link #request}, for callers that have no one to retry: a full queue or a superseded analysis is stored as
     * a NOT_EXECUTED run with its reason ({@link Start#RECORDED}), so later recovery sees the attempt and never takes it
     * for missing work.
     */
    public Requested requestAutomatic(long analysisId, boolean includeOptional) {
        return request(analysisId, includeOptional, Mode.AUTOMATIC);
    }

    private Requested request(long analysisId, boolean includeOptional, Mode mode) {
        RunRecord run = runs.find(analysisId).orElse(null);
        if (run == null) {
            return new Requested(Start.NOT_FOUND, null, "Analysis " + analysisId + " not found");
        }
        if (run.status() != RunStatus.COMPLETED) {
            return new Requested(Start.NOT_READY, null, "Analysis " + analysisId + " has not completed");
        }
        Optional<TestExecutionRun> latest = store.latest(analysisId);
        if (latest.isPresent() && latest.get().status().isActive()) {
            return new Requested(Start.EXISTING, latest.get(), "A test execution of this analysis is already in progress");
        }
        Optional<TiaRun> state = tia.findRun(analysisId);
        boolean impactReady = state.isPresent() && state.get().status() == TiaStatus.COMPLETED;
        Optional<TestImpactReport> report = impactReady ? tia.report(analysisId) : Optional.empty();
        List<SelectedTest> selected = report.map(r -> SelectedTests.from(r, includeOptional)).orElse(List.of());

        boolean automatic = mode == Mode.AUTOMATIC;
        Optional<String> head = Optional.empty();
        if (enabled && impactReady && run.prNumber() != null && run.headSha().equals(state.get().headSha())) {
            try {
                head = heads.headRepository(run);
            } catch (RuntimeException e) {
                // unknown stays unknown
            }
        }
        ExecutionEligibility.Decision decision = ExecutionEligibility.decide(new ExecutionEligibility.Facts(enabled,
                run.prNumber() != null, !automatic || automaticPushes, impactReady && report.isPresent(),
                impactReady && run.headSha().equals(state.get().headSha()), head, run.repository(), selected.size(),
                automatic && supersession.test(run), permits.availablePermits() > 0));
        switch (decision.outcome()) {
            case NOT_READY -> {
                String text = ExecutionEligibility.TEST_IMPACT_STALE.equals(decision.code()) ? decision.reason()
                        : "Test impact analysis has not completed for analysis " + analysisId;
                return new Requested(Start.NOT_READY, null, text);
            }
            case DECLINE -> {
                if (ExecutionEligibility.QUEUE_FULL.equals(decision.code()) && !automatic) {
                    return new Requested(Start.BUSY, null, "Too many test executions are queued; try again shortly");
                }
                return record(run, includeOptional, selected, decision.reason());
            }
            default -> {
            }
        }
        if (!permits.tryAcquire()) {
            // lost a race for the last slot
            if (automatic) {
                return record(run, includeOptional, selected, "QUEUE_FULL: too many test executions are queued");
            }
            return new Requested(Start.BUSY, null, "Too many test executions are queued; try again shortly");
        }
        EnqueueResult queued;
        try {
            queued = store.enqueue(new NewExecutionRun(analysisId, run.repository(), run.prNumber(), run.headSha(),
                    includeOptional, ExecutionStatus.QUEUED, null, ids(selected)));
        } catch (RuntimeException e) {
            permits.release();
            throw e;
        }
        if (!queued.created()) {
            permits.release();
            return new Requested(Start.EXISTING, queued.run(), "A test execution of this analysis is already in progress");
        }
        TestExecutionRun created = queued.run();
<<<<<<< HEAD
        LeaseKeeper.Held held = null;
        LeaseKeeper keeper = leases;
        if (keeper != null) {
            try {
                held = keeper.acquire(LeaseKeys.execution(created.id())).orElse(null);
            } catch (RuntimeException e) {
                held = null;
            }
            if (held == null) {
                permits.release();
                store.finish(created.id(), ExecutionFinish.withoutResults(ExecutionStatus.FAILED,
                        "LEASE_UNAVAILABLE: the run could not be claimed by this worker", null, selected.size(), 0, null, null),
                        notRun(selected));
                notifyFinished(created.id());
                return new Requested(Start.BUSY, null, "The test execution could not be claimed; try again shortly");
            }
        }
        final LeaseKeeper.Held claimed = held;
        try {
            executor.execute(() -> execute(created, run, selected, claimed));
        } catch (RejectedExecutionException e) {
            permits.release();
            if (held != null) {
                held.close();
            }
=======
        try {
            executor.execute(() -> execute(created, run, selected));
        } catch (RejectedExecutionException e) {
            permits.release();
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
            store.finish(created.id(), ExecutionFinish.withoutResults(ExecutionStatus.FAILED,
                    "EXECUTOR_REJECTED: the execution queue refused the run", null, selected.size(), 0, null, null),
                    notRun(selected));
            notifyFinished(created.id());
            return new Requested(Start.BUSY, null, "Too many test executions are queued; try again shortly");
        }
        return new Requested(Start.STARTED, created, "Test execution queued");
    }

    private Requested record(RunRecord run, boolean includeOptional, List<SelectedTest> selected, String reason) {
        EnqueueResult e = store.enqueue(new NewExecutionRun(run.id(), run.repository(), run.prNumber(), run.headSha(),
                includeOptional, ExecutionStatus.NOT_EXECUTED, reason, ids(selected)));
        if (!e.created()) {
            return new Requested(Start.EXISTING, e.run(), "A test execution of this analysis is already in progress");
        }
        notifyFinished(e.run().id());
        return new Requested(Start.RECORDED, e.run(), reason);
    }

    // ------------------------------------------------------------------ execution (runs on the executor)

<<<<<<< HEAD
    private void execute(TestExecutionRun queued, RunRecord analysis, List<SelectedTest> selected, LeaseKeeper.Held held) {
=======
    private void execute(TestExecutionRun queued, RunRecord analysis, List<SelectedTest> selected) {
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
        long id = queued.id();
        long startedAt = System.nanoTime();
        Path tree = null;
        boolean finished = false;
        try {
<<<<<<< HEAD
            if (!(held == null ? store.markRunning(id) : store.markRunning(id, held.lease()))) {
=======
            if (!store.markRunning(id)) {
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
                finished = true; // already ended by someone else (startup recovery): leave it alone
                return;
            }
            if (superseded(analysis)) {
<<<<<<< HEAD
                finished = declineSuperseded(id, selected, startedAt, held);
=======
                finished = declineSuperseded(id, selected, startedAt);
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
                return;
            }
            Engine e = engine.get();
            tree = tempRoot == null ? Files.createTempDirectory("repoimpact-exec-")
                    : Files.createTempDirectory(tempRoot, "repoimpact-exec-");
            exporter.export(analysis, tree);
            ExecutionPlan plan = e.planner().plan(tree, selected);
            if (!plan.ready()) {
                finished = complete(id, ExecutionFinish.withoutResults(plan.status(), redactor.redact(plan.reason()),
<<<<<<< HEAD
                        plan.buildTool().name(), selected.size(), millis(startedAt), null, null), notRun(selected), held);
                return;
            }
            if (superseded(analysis)) { // the last moment before the container starts
                finished = declineSuperseded(id, selected, startedAt, held);
=======
                        plan.buildTool().name(), selected.size(), millis(startedAt), null, null), notRun(selected));
                return;
            }
            if (superseded(analysis)) { // the last moment before the container starts
                finished = declineSuperseded(id, selected, startedAt);
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
                return;
            }
            SandboxResult sandbox = e.sandbox().run(new SandboxRequest(id, SandboxRequest.newContainerName(id), tree,
                    plan.arguments()));
            Concluded c = conclude(sandbox, plan, selected, millis(startedAt));
<<<<<<< HEAD
            finished = complete(id, c.finish(), c.rows(), held);
        } catch (Exception | StackOverflowError ex) {
            finished = complete(id, ExecutionFinish.withoutResults(ExecutionStatus.FAILED,
                    "INTERNAL_ERROR: " + ex.getClass().getSimpleName(), null, selected.size(), millis(startedAt), null,
                    cap(redactor.redact(ex.getMessage()))), notRun(selected), held);
            recordClassification(id, ex, held);
        } finally {
            if (!finished) {
                complete(id, ExecutionFinish.withoutResults(ExecutionStatus.FAILED, "INTERNAL_ERROR: the run was aborted",
                        null, selected.size(), millis(startedAt), null, null), notRun(selected), held);
=======
            finished = complete(id, c.finish(), c.rows());
        } catch (Exception | StackOverflowError ex) {
            finished = complete(id, ExecutionFinish.withoutResults(ExecutionStatus.FAILED,
                    "INTERNAL_ERROR: " + ex.getClass().getSimpleName(), null, selected.size(), millis(startedAt), null,
                    cap(redactor.redact(ex.getMessage()))), notRun(selected));
        } finally {
            if (!finished) {
                complete(id, ExecutionFinish.withoutResults(ExecutionStatus.FAILED, "INTERNAL_ERROR: the run was aborted",
                        null, selected.size(), millis(startedAt), null, null), notRun(selected));
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
            }
            if (tree != null) {
                deleteQuietly(tree);
            }
<<<<<<< HEAD
            if (held != null) {
                held.close();
            }
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
            permits.release();
        }
    }

    private boolean superseded(RunRecord analysis) {
        try {
            return supersession.test(analysis);
        } catch (RuntimeException e) {
            return false; // a failing check must not block a run that passed every other rule
        }
    }

<<<<<<< HEAD
    private boolean declineSuperseded(long id, List<SelectedTest> selected, long startedAt, LeaseKeeper.Held held) {
        return complete(id, ExecutionFinish.withoutResults(ExecutionStatus.NOT_EXECUTED,
                ExecutionEligibility.SUPERSEDED_BY_NEWER_ANALYSIS + ": a newer analysis of this pull request exists, so "
                        + "these tests were not run", null, selected.size(), millis(startedAt), null, null), notRun(selected), held);
=======
    private boolean declineSuperseded(long id, List<SelectedTest> selected, long startedAt) {
        return complete(id, ExecutionFinish.withoutResults(ExecutionStatus.NOT_EXECUTED,
                ExecutionEligibility.SUPERSEDED_BY_NEWER_ANALYSIS + ": a newer analysis of this pull request exists, so "
                        + "these tests were not run", null, selected.size(), millis(startedAt), null, null), notRun(selected));
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
    }

    private record Concluded(ExecutionFinish finish, List<TestExecutionResult> rows) {
    }

    /** Turns a finished sandbox run into its stored form. Only a COMPLETED verdict counts any test as having run. */
    private Concluded conclude(SandboxResult sandbox, ExecutionPlan plan, List<SelectedTest> selected, long millis) {
        SurefireReportParser.Parsed parsed = null;
        String parseError = null;
        if (sandbox.resultZip() != null) {
            try {
                parsed = SurefireReportParser.parse(sandbox.resultZip());
            } catch (SurefireReportParser.ResultFormatException e) {
                parseError = e.getMessage();
            }
        } else if (sandbox.kind() == SandboxResult.Kind.EXITED) {
            parseError = "the sandbox returned no result";
        }
        ExecutionClassifier.Verdict verdict = ExecutionClassifier.classify(sandbox, parsed, parseError, selected.size());
        ResultReconciler.Reconciled rec = verdict.status() == ExecutionStatus.COMPLETED && parsed != null
                ? ResultReconciler.reconcile(selected, parsed.cases())
                : ResultReconciler.none(selected);

        List<String> notes = new ArrayList<>();
        if (sandbox.error() != null) {
            notes.add(sandbox.error());
        }
        if (parseError != null) {
            notes.add(parseError);
        }
        if (parsed != null) {
            parsed.warnings().stream().limit(MAX_NOTES).forEach(notes::add);
        }
        String log = redactor.redact(sandbox.logTail());
        if (log != null && sandbox.logTruncated()) {
            log = "[log truncated: only the last part is kept]\n" + log;
        }
        ExecutionFinish finish = new ExecutionFinish(verdict.status(), redactor.redact(verdict.reason()),
                plan.buildTool().name(), rec.selected(), rec.executed(), rec.passed(), rec.failed(), rec.errors(),
                rec.skipped(), rec.notRun(), millis, log,
                notes.isEmpty() ? null : cap(redactor.redact(String.join("\n", notes))));
        List<TestExecutionResult> rows = new ArrayList<>();
        for (ResultReconciler.Entry e : rec.entries()) {
            rows.add(new TestExecutionResult(e.testId(), e.outcome(), e.durationMillis(), redactor.redact(e.failureType()),
                    redactor.redact(e.failureMessage()), redactor.redact(e.failureExcerpt())));
        }
        return new Concluded(finish, rows);
    }

    /** Stores the end of a run; a failing store gets one more, smaller attempt. True when something was stored or the run was already final. */
<<<<<<< HEAD
    private boolean complete(long id, ExecutionFinish finish, List<TestExecutionResult> rows, LeaseKeeper.Held held) {
        try {
            storeFinish(id, finish, rows, held);
            notifyFinished(id);
            return true;
        } catch (LeaseLostException lost) {
            return discarded(id);
=======
    private boolean complete(long id, ExecutionFinish finish, List<TestExecutionResult> rows) {
        try {
            store.finish(id, finish, rows);
            notifyFinished(id);
            return true;
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
        } catch (RuntimeException first) {
            LOG.log(System.Logger.Level.ERROR, "Could not store the end of test execution {0}: {1}", id,
                    first.getClass().getSimpleName());
            try {
<<<<<<< HEAD
                storeFinish(id, ExecutionFinish.withoutResults(ExecutionStatus.FAILED, "INTERNAL_ERROR: results could not be stored",
                        finish.buildTool(), finish.selected(), finish.durationMillis(), null, null), List.of(), held);
                notifyFinished(id);
                return true;
            } catch (LeaseLostException lost) {
                return discarded(id);
=======
                store.finish(id, ExecutionFinish.withoutResults(ExecutionStatus.FAILED, "INTERNAL_ERROR: results could not be stored",
                        finish.buildTool(), finish.selected(), finish.durationMillis(), null, null), List.of());
                notifyFinished(id);
                return true;
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
            } catch (RuntimeException second) {
                LOG.log(System.Logger.Level.ERROR, "Test execution {0} stays active until the next start-up recovery", id);
                return true; // nothing more can be done here; recovery marks it INTERRUPTED
            }
        }
    }

<<<<<<< HEAD
    private void storeFinish(long id, ExecutionFinish finish, List<TestExecutionResult> rows, LeaseKeeper.Held held) {
        if (held == null) {
            store.finish(id, finish, rows);
        } else {
            store.finish(id, finish, rows, held.lease());
        }
        MetricsRegistry.count(metrics, Metrics.JOBS_FINISHED, "execution", String.valueOf(finish.status()).toLowerCase(java.util.Locale.ROOT));
    }

    /** The lease is gone, so another instance owns the run: this worker's result is dropped and nobody is notified. */
    private boolean discarded(long id) {
        LOG.log(System.Logger.Level.WARNING, "Test execution {0} lost its lease; this worker's result is discarded", id);
        return true;
    }

=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
    // ------------------------------------------------------------------ start-up recovery

    /**
     * Call once at start-up. Runs left QUEUED or RUNNING by a crash become INTERRUPTED, and, when execution is enabled,
     * containers left behind are removed. Never throws.
     *
     * @return how many runs were marked INTERRUPTED
     */
    public int recoverStale() {
        int interrupted = 0;
        try {
            interrupted = store.interruptActive("INTERRUPTED: the application restarted while this run was queued or running");
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.ERROR, "Start-up recovery of test executions failed: {0}", e.getClass().getSimpleName());
        }
        if (enabled) {
            try {
                int removed = engine.get().sandbox().removeLeftovers();
                if (removed > 0) {
                    LOG.log(System.Logger.Level.INFO, "Removed {0} leftover sandbox container(s)", removed);
                }
            } catch (RuntimeException e) {
                LOG.log(System.Logger.Level.WARNING, "Could not remove leftover sandbox containers: {0}", e.getClass().getSimpleName());
            }
        }
        return interrupted;
    }

<<<<<<< HEAD
    /**
     * Removes the containers one run left behind (used by lease recovery, which settles runs one at a time and must not
     * touch other instances' containers). Best effort; never throws.
     */
    public void removeLeftovers(long runId) {
        if (!enabled) {
            return;
        }
        try {
            engine.get().sandbox().removeLeftovers(runId);
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "Could not remove containers of test execution {0}: {1}", runId,
                    e.getClass().getSimpleName());
        }
    }

=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
    // ------------------------------------------------------------------ helpers

    private static List<String> ids(List<SelectedTest> selected) {
        return selected.stream().map(SelectedTest::testId).toList();
    }

    private static List<TestExecutionResult> notRun(List<SelectedTest> selected) {
        return selected.stream().map(t -> new TestExecutionResult(t.testId(), TestOutcome.NOT_RUN, 0, null, null, null)).toList();
    }

    private static long millis(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000L;
    }

    private static String cap(String text) {
        return text == null || text.length() <= MAX_ERROR_CHARS ? text : text.substring(0, MAX_ERROR_CHARS);
    }

    private static void deleteQuietly(Path dir) {
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        } catch (IOException ignored) {
            // best effort: the temp folder is outside the application's data
        }
    }
}
