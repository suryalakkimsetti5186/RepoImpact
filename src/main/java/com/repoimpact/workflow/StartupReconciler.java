package com.repoimpact.workflow;

import com.repoimpact.exec.AnalysisSupersession;
import com.repoimpact.github.WebhookEvent;
import com.repoimpact.pr.PrCommentService;
import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.RunRecord;
import com.repoimpact.store.RunStatus;
import com.repoimpact.store.TestExecutionRun;
import com.repoimpact.store.TestExecutionStore;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Fills in workflow steps that have <em>no record at all</em> after a restart. It never repeats anything that was
 * attempted.
 *
 * <p>What counts as missing:
 * <ul>
 *   <li><b>An execution request</b>: a completed analysis whose test impact is complete for the analysed commit and
 *       that has no execution row. Any row, whatever its status (COMPLETED, FAILED, TIMED_OUT, BUILD_FAILED,
 *       INTERRUPTED, NOT_EXECUTED including QUEUE_FULL / SUPERSEDED / FORK declines, QUEUED, RUNNING), means "attempted"
 *       and is left alone. The request itself goes through {@link PipelineCoordinator#afterImpact}, so the eligibility
 *       rules, fork protection and the per-analysis duplicate guard are exactly those of the live pipeline.</li>
 *   <li><b>A comment</b>: the pull request has no comment record, or the stored comment no longer matches the stored
 *       results (the run finished after the last post), or the last attempt failed and fewer than
 *       {@code maxCommentAttempts} were made. Whether anything must be sent is decided from stored state only
 *       ({@link PrCommentService#gap}); sending goes through the {@link CommentScheduler}, so repeats are coalesced and
 *       an unchanged text is never posted twice.</li>
 * </ul>
 *
 * <p>Scope and limits. Only analyses created within {@code lookback} and at most {@code maxItems} per step are
 * examined, newest first, so switching a flag on in an old database never replays history. Pull requests that a newer
 * analysis has replaced are skipped (no decline is stored for them). Pushes are skipped unless
 * {@code run-tests-on-push} is on, so no decline is created for something that is off by configuration. Nothing is
 * examined for a feature whose flag is off: with {@code auto-run-tests=false} no execution is requested, with
 * {@code auto-comment=false} (or comments disabled) nothing is read from or sent to GitHub.
 *
 * <p>Safe to repeat and to run twice at once: an overlapping call returns immediately, and the coordinator and the
 * scheduler hold their own guards. Like the other recovery steps this assumes one application instance per database.
 */
public class StartupReconciler {

    /** Counters of one pass. {@code skipped} is true when another pass was already running. */
    public record Report(boolean skipped, int examined, int executionsRequested, int declinesRecorded,
                         int alreadyAttempted, int notReady, int requestFailures, int commentsScheduled,
                         int commentsUpToDate, int commentRetriesExhausted) {
        static Report skippedPass() {
            return new Report(true, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        }
    }

    /** The limits of a pass. */
    public record Limits(Duration lookback, int maxItems, int maxCommentAttempts) {
        public Limits {
            if (lookback == null || lookback.isNegative()) {
                throw new IllegalArgumentException("lookback must not be negative");
            }
            maxItems = Math.max(1, maxItems);
            maxCommentAttempts = Math.max(1, maxCommentAttempts);
        }

        public static Limits defaults() {
            return new Limits(Duration.ofHours(24), 20, 3);
        }
    }

    /** What the reconciler needs to know about comments; {@link PrCommentService} fits via {@link #of}. */
    public interface Comments {
        boolean enabled();

        PrCommentService.GapReport gap(long analysisId);

        static Comments of(PrCommentService service) {
            return new Comments() {
                @Override
                public boolean enabled() {
                    return service.enabled();
                }

                @Override
                public PrCommentService.GapReport gap(long analysisId) {
                    return service.gap(analysisId);
                }
            };
        }
    }

    private final WorkflowSettings settings;
    private final AnalysisStore runs;
    private final TestExecutionStore executions;
    private final PipelineCoordinator coordinator;
    private final CommentScheduler scheduler;
    private final Comments comments;
    private final Predicate<RunRecord> superseded;
    private final Limits limits;
    private final Clock clock;
    private final Consumer<String> log;
    private final AtomicBoolean running = new AtomicBoolean();

    public StartupReconciler(WorkflowSettings settings, AnalysisStore runs, TestExecutionStore executions,
                             PipelineCoordinator coordinator, CommentScheduler scheduler, Comments comments, Limits limits,
                             Clock clock, Consumer<String> log) {
        this.settings = settings;
        this.runs = runs;
        this.executions = executions;
        this.coordinator = coordinator;
        this.scheduler = scheduler;
        this.comments = comments;
        this.superseded = new AnalysisSupersession(runs);
        this.limits = limits;
        this.clock = clock;
        this.log = log == null ? m -> {
        } : log;
    }

    /** Runs one pass on {@code executor}, so start-up is not held up. Failures are logged, never thrown. */
    public void startIn(Executor executor) {
        executor.execute(() -> {
            try {
                Report r = reconcile();
                log.accept("Start-up reconciliation: " + r);
            } catch (RuntimeException e) {
                log.accept("Start-up reconciliation failed (" + e.getClass().getSimpleName() + ")");
            }
        });
    }

    public Report reconcile() {
        if (!settings.autoRunTests() && !settings.autoComment()) {
            return new Report(false, 0, 0, 0, 0, 0, 0, 0, 0, 0); // nothing is on: nothing to fill in, nothing is read
        }
        if (!running.compareAndSet(false, true)) {
            return Report.skippedPass();
        }
        try {
            return pass();
        } finally {
            running.set(false);
        }
    }

    private Report pass() {
        Instant since = clock.instant().minus(limits.lookback());
        List<RunRecord> candidates = candidates(since);
        int requested = 0, declined = 0, attempted = 0, notReady = 0, failed = 0;
        if (settings.autoRunTests()) {
            int asked = 0;
            for (RunRecord run : candidates) {
                if (asked >= limits.maxItems()) {
                    break;
                }
                if (!worthRequesting(run)) {
                    continue;
                }
                asked++;
                PipelineCoordinator.Outcome outcome = coordinator.afterImpact(run.id());
                switch (outcome) {
                    case REQUESTED, ALREADY_ACTIVE -> requested++;
                    case DECLINE_RECORDED -> declined++;
                    case ALREADY_ATTEMPTED, REQUEST_IN_PROGRESS -> attempted++;
                    case REQUEST_FAILED -> failed++;
                    default -> notReady++;
                }
            }
        }
        int scheduled = 0, upToDate = 0, exhausted = 0;
        if (settings.autoComment() && comments.enabled()) {
            int looked = 0;
            for (RunRecord run : candidates) {
                if (looked >= limits.maxItems()) {
                    break;
                }
                if (run.kind() != WebhookEvent.Kind.PULL_REQUEST || run.prNumber() == null
                        || !coordinator.impactReady(run.id()) || executionActive(run.id())) {
                    continue; // pushes have no comment; incomplete results are not reported; a live run reports itself
                }
                PrCommentService.GapReport gap = comments.gap(run.id());
                switch (gap.gap()) {
                    case NOT_APPLICABLE -> {
                    }
                    case UP_TO_DATE -> upToDate++;
                    case MISSING, OUTDATED -> {
                        looked++;
                        if (scheduler.schedule(run.id()) == CommentScheduler.Scheduled.QUEUED) {
                            scheduled++;
                        }
                    }
                    case LAST_ATTEMPT_FAILED -> {
                        looked++;
                        if (gap.attempts() >= limits.maxCommentAttempts()) {
                            exhausted++;
                        } else if (scheduler.schedule(run.id()) == CommentScheduler.Scheduled.QUEUED) {
                            scheduled++;
                        }
                    }
                }
            }
        }
        return new Report(false, candidates.size(), requested, declined, attempted, notReady, failed, scheduled, upToDate,
                exhausted);
    }

    private List<RunRecord> candidates(Instant since) {
        List<RunRecord> out = new ArrayList<>();
        for (RunRecord run : runs.recent(null, limits.maxItems() * 20)) { // newest first
            if (run.createdAt() != null && run.createdAt().isBefore(since)) {
                continue;
            }
            if (run.status() == RunStatus.COMPLETED) {
                out.add(run);
            }
        }
        return out;
    }

    /** A completed analysis with no execution row that the live pipeline would also have asked for. */
    private boolean worthRequesting(RunRecord run) {
        if (executions.latest(run.id()).isPresent()) {
            return false; // attempted, whatever the outcome
        }
        if (run.kind() == WebhookEvent.Kind.PULL_REQUEST) {
            return !superseded.test(run);
        }
        return settings.runTestsOnPush();
    }

    private boolean executionActive(long analysisId) {
        Optional<TestExecutionRun> latest = executions.latest(analysisId);
        return latest.isPresent() && latest.get().status().isActive();
    }
}
