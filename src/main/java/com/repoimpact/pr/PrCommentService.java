package com.repoimpact.pr;

import com.repoimpact.exec.ExecutionStatus;
import com.repoimpact.exec.Redactor;
import com.repoimpact.exec.TestOutcome;
import com.repoimpact.github.WebhookEvent;
import com.repoimpact.pr.GitHubApiException.Kind;
import com.repoimpact.store.AnalysisStore;
<<<<<<< HEAD
import com.repoimpact.store.LeaseKeys;
import com.repoimpact.workflow.LeaseKeeper;
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
import com.repoimpact.store.RunRecord;
import com.repoimpact.store.RunStatus;
import com.repoimpact.store.StoredReport;
import com.repoimpact.store.TestExecutionResult;
import com.repoimpact.store.TestExecutionRun;
import com.repoimpact.store.TestExecutionStore;
import com.repoimpact.store.TestImpactStore;
import com.repoimpact.tia.TestImpactReport;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Creates or updates the single RepoImpact comment of a pull request.
 *
 * <ul>
 *   <li><b>One comment per pull request.</b> The id of the comment is remembered; if that memory is lost the comment is
 *       found again by the hidden marker on its first line. Updates are serialised per pull request.</li>
 *   <li><b>Newest analysis wins.</b> If a newer analysis of the same pull request exists, an older one neither creates
 *       nor edits the comment; the state store refuses an older analysis as a second guard.</li>
 *   <li><b>Bounded time.</b> One call uses at most {@code budget} in total, including waiting for the per-pull-request
 *       lock, GitHub retries and rate-limit waits.</li>
 *   <li><b>No secrets.</b> Errors are stored and thrown only after redaction.</li>
 * </ul>
 *
 * Nothing calls {@link #publish} automatically in Phase 7.3; it is reached only by the REST endpoint.
 */
public class PrCommentService {

    public enum Outcome { POSTED, UPDATED, UNCHANGED, NOT_POSTED }

    /** {@code reason} is set only for {@code NOT_POSTED}: COMMENTS_DISABLED, NOT_A_PULL_REQUEST or SUPERSEDED_BY_NEWER_ANALYSIS. */
    public record Result(Outcome outcome, String reason, String commentUrl) {
    }

    public static final class AnalysisNotFoundException extends RuntimeException {
        public AnalysisNotFoundException(long id) {
            super("Analysis " + id + " does not exist");
        }
    }

    public static final class AnalysisNotReadyException extends RuntimeException {
        public AnalysisNotReadyException(long id) {
            super("Analysis " + id + " has not completed yet");
        }
    }

    private static final int STRIPES = 64;
    private static final int RECENT_WINDOW = 500;
    private static final int FAILURE_PAGE = 100;
    /** Shared by all instances in this JVM, so two services can never edit one pull request at the same time. */
    private static final ReentrantLock[] LOCKS = new ReentrantLock[STRIPES];

    static {
        for (int i = 0; i < STRIPES; i++) {
            LOCKS[i] = new ReentrantLock();
        }
    }

    private final AnalysisStore runs;
    private final TestImpactStore tia;
    private final TestExecutionStore executions;
    private final PrCommentStore states;
    private final PullRequestCommentApi api;
    private final PrCommentRenderer renderer;
    private final Redactor redactor;
    private final boolean enabled;
    private final Duration budget;
    private final Clock clock;
<<<<<<< HEAD
    private volatile LeaseKeeper commentLeases;
    private volatile java.util.function.LongConsumer pause = PrCommentService::sleepQuietly;

    /**
     * Makes the per-pull-request lock a database lease as well as a JVM lock, so two instances cannot publish competing
     * updates for the same repository and pull request. The lease is renewed by the keeper while the update runs.
     */
    public void commentLocks(LeaseKeeper keeper) {
        this.commentLeases = keeper;
    }

    /** Replaces the wait between attempts to take the database lease (tests); the wait never exceeds the budget. */
    void pauseWith(java.util.function.LongConsumer pause) {
        this.pause = pause;
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768

    public PrCommentService(AnalysisStore runs, TestImpactStore tia, TestExecutionStore executions, PrCommentStore states,
                            PullRequestCommentApi api, PrCommentRenderer renderer, Redactor redactor, boolean enabled,
                            Duration budget, Clock clock) {
        this.runs = runs;
        this.tia = tia;
        this.executions = executions;
        this.states = states;
        this.api = api;
        this.renderer = renderer;
        this.redactor = redactor;
        this.enabled = enabled;
        this.budget = budget;
        this.clock = clock;
    }

    public boolean enabled() {
        return enabled;
    }

    /** The remembered state of the pull request of this analysis (empty for pushes, unknown analyses and never-commented PRs). */
    public Optional<PrCommentState> state(long analysisId) {
        return runs.find(analysisId)
                .filter(r -> r.prNumber() != null)
                .flatMap(r -> states.find(r.repository(), r.prNumber()));
    }

    /** What is missing on GitHub for an analysis, found from stored state only; nothing is sent. */
    public enum Gap {
        /** Comments are off, not a pull request, analysis not completed, or a newer analysis exists. */
        NOT_APPLICABLE,
        /** The stored comment already has exactly the text the current results would give. */
        UP_TO_DATE,
        /** No comment has ever been recorded for the pull request. */
        MISSING,
        /** A comment exists but the results have changed since (for example the run finished after the last post). */
        OUTDATED,
        /** The last attempt failed. {@code attempts} says how many were made. */
        LAST_ATTEMPT_FAILED
    }

    public record GapReport(Gap gap, int attempts) {
    }

    /** Read-only: renders the report locally and compares it with the remembered state. Never calls GitHub. */
    public GapReport gap(long analysisId) {
        Optional<RunRecord> found = runs.find(analysisId);
        if (found.isEmpty() || !enabled) {
            return new GapReport(Gap.NOT_APPLICABLE, 0);
        }
        RunRecord run = found.get();
        if (run.kind() != WebhookEvent.Kind.PULL_REQUEST || run.prNumber() == null || run.status() != RunStatus.COMPLETED
                || superseded(run)) {
            return new GapReport(Gap.NOT_APPLICABLE, 0);
        }
        Optional<PrCommentState> known = states.find(run.repository(), run.prNumber());
        if (known.isEmpty()) {
            return new GapReport(Gap.MISSING, 0);
        }
        PrCommentState state = known.get();
        if (state.status() == PrCommentStatus.FAILED) {
            return new GapReport(Gap.LAST_ATTEMPT_FAILED, state.attempts());
        }
        boolean same = state.commentId() != null && sha256(renderer.render(collect(run))).equals(state.bodyHash());
        return new GapReport(same ? Gap.UP_TO_DATE : Gap.OUTDATED, state.attempts());
    }

    public Result publish(long analysisId) throws GitHubApiException {
        RunRecord run = runs.find(analysisId).orElseThrow(() -> new AnalysisNotFoundException(analysisId));
        if (!enabled) {
            return notPosted("COMMENTS_DISABLED");
        }
        if (run.kind() != WebhookEvent.Kind.PULL_REQUEST || run.prNumber() == null) {
            return notPosted("NOT_A_PULL_REQUEST");
        }
        if (run.status() != RunStatus.COMPLETED) {
            throw new AnalysisNotReadyException(analysisId);
        }
        Deadline deadline = Deadline.after(budget);
        ReentrantLock lock = LOCKS[Math.floorMod((run.repository() + "#" + run.prNumber()).hashCode(), STRIPES)];
        if (!acquire(lock, deadline)) {
            throw new GitHubApiException(Kind.TEMPORARY_FAILURE, "Another update of this pull request comment is in progress");
        }
<<<<<<< HEAD
        LeaseKeeper.Held held = null;
        try {
            LeaseKeeper keeper = commentLeases;
            if (keeper != null) {
                held = acquireLease(keeper, run, deadline);
                if (held == null) {
                    throw new GitHubApiException(Kind.TEMPORARY_FAILURE,
                            "Another update of this pull request comment is in progress");
                }
            }
            return publishLocked(run, deadline);
        } finally {
            if (held != null) {
                held.close();
            }
=======
        try {
            return publishLocked(run, deadline);
        } finally {
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
            lock.unlock();
        }
    }

<<<<<<< HEAD
    /** Takes the database lease of this pull request's comment, waiting for another instance until the budget is used. */
    private LeaseKeeper.Held acquireLease(LeaseKeeper keeper, RunRecord run, Deadline deadline) {
        String key = LeaseKeys.comment(run.repository(), run.prNumber());
        while (true) {
            try {
                Optional<LeaseKeeper.Held> got = keeper.acquire(key);
                if (got.isPresent()) {
                    return got.get();
                }
            } catch (RuntimeException e) {
                return null; // the database is not answering: do not publish without the lock
            }
            long left = deadline.remainingMillis();
            if (left <= 0 || Thread.currentThread().isInterrupted()) {
                return null;
            }
            pause.accept(Math.min(200, left));
        }
    }

=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
    private static boolean acquire(ReentrantLock lock, Deadline deadline) {
        try {
            return lock.tryLock(Math.max(1, deadline.remainingMillis()), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private Result publishLocked(RunRecord run, Deadline deadline) throws GitHubApiException {
        String repo = run.repository();
        int pr = run.prNumber();
        if (superseded(run)) {
            return notPosted("SUPERSEDED_BY_NEWER_ANALYSIS");
        }
        String body = renderer.render(collect(run));
        String hash = sha256(body);
        Optional<PrCommentState> known = states.find(repo, pr);
        int attempts = known.map(PrCommentState::attempts).orElse(0) + 1;
        Long commentId = known.map(PrCommentState::commentId).orElse(null);
        String url = known.map(PrCommentState::commentUrl).orElse(null);

        try {
            if (commentId != null && known.get().status() != PrCommentStatus.FAILED && hash.equals(known.get().bodyHash())) {
                return record(run, commentId, url, hash, PrCommentStatus.UNCHANGED, attempts, known);
            }
            if (commentId != null) {
                try {
                    RemoteComment c = api.update(repo, commentId, body, deadline);
                    return record(run, c.id(), c.htmlUrl(), hash, PrCommentStatus.UPDATED, attempts, known);
                } catch (GitHubApiException e) {
                    if (e.kind() != Kind.NOT_FOUND) {
                        throw e;
                    }
                    commentId = null; // deleted on GitHub: find or create again
                }
            }
            for (RemoteComment candidate : markedComments(api.listComments(repo, pr, deadline))) {
                if (superseded(run)) {
                    return notPosted("SUPERSEDED_BY_NEWER_ANALYSIS");
                }
                if (candidate.body().equals(body)) {
                    return record(run, candidate.id(), candidate.htmlUrl(), hash, PrCommentStatus.UNCHANGED, attempts, known);
                }
                try {
                    RemoteComment c = api.update(repo, candidate.id(), body, deadline);
                    return record(run, c.id(), c.htmlUrl(), hash, PrCommentStatus.UPDATED, attempts, known);
                } catch (GitHubApiException e) {
                    if (e.kind() != Kind.FORBIDDEN && e.kind() != Kind.NOT_FOUND) {
                        throw e;
                    }
                    // not ours to edit (for example a comment someone else wrote that starts like ours): try the next one
                }
            }
            if (superseded(run)) {
                return notPosted("SUPERSEDED_BY_NEWER_ANALYSIS");
            }
            RemoteComment created = api.create(repo, pr, body, deadline);
            return record(run, created.id(), created.htmlUrl(), hash, PrCommentStatus.POSTED, attempts, known);
        } catch (GitHubApiException e) {
            remember(run, known, e, attempts);
            throw redacted(e);
        }
    }

    // ------------------------------------------------------------------ helpers

    private static List<RemoteComment> markedComments(List<RemoteComment> all) {
        List<RemoteComment> out = new ArrayList<>();
        for (RemoteComment c : all) {
            if (c.body() != null && c.body().startsWith(PrCommentRenderer.MARKER)) {
                out.add(c);
            }
        }
        out.sort(Comparator.comparingLong(RemoteComment::id));
        return out;
    }

    /** True when a newer analysis of the same pull request exists, or has already been recorded for it. */
    private boolean superseded(RunRecord run) {
        for (RunRecord other : runs.recent(run.repository(), RECENT_WINDOW)) {
            if (other.id() > run.id() && other.kind() == WebhookEvent.Kind.PULL_REQUEST
                    && run.prNumber().equals(other.prNumber())) {
                return true;
            }
        }
        return states.find(run.repository(), run.prNumber()).map(s -> s.analysisId() > run.id()).orElse(false);
    }

    private PrCommentInput collect(RunRecord run) {
        StoredReport report = runs.report(run.id()).orElse(null);
        var summary = tia.report(run.id()).map(TestImpactReport::summary).orElse(null);
        TestExecutionRun ex = executions.latest(run.id())
                .filter(e -> run.headSha().equals(e.headSha()))
                .orElse(null);
        List<TestExecutionResult> failures = new ArrayList<>();
        if (ex != null && ex.status() == ExecutionStatus.COMPLETED) {
            failures.addAll(executions.results(ex.id(), TestOutcome.FAILED, 0, FAILURE_PAGE).items());
            failures.addAll(executions.results(ex.id(), TestOutcome.ERROR, 0, FAILURE_PAGE).items());
        }
        return new PrCommentInput(run, report == null ? List.of() : report.changedMethods(),
                report == null ? List.of() : report.affectedMethods(), summary, ex, failures);
    }

    private Result record(RunRecord run, long commentId, String url, String hash, PrCommentStatus status, int attempts,
                          Optional<PrCommentState> known) {
        Instant now = clock.instant();
        PrCommentState state = new PrCommentState(run.repository(), run.prNumber(), commentId, url, hash, run.id(),
                run.headSha(), status, null, attempts, known.map(PrCommentState::createdAt).orElse(now), now);
        if (!states.save(state)) {
            return notPosted("SUPERSEDED_BY_NEWER_ANALYSIS");
        }
        return new Result(Outcome.valueOf(status.name()), null, url);
    }

    private void remember(RunRecord run, Optional<PrCommentState> known, GitHubApiException e, int attempts) {
        try {
            Instant now = clock.instant();
            states.save(new PrCommentState(run.repository(), run.prNumber(), known.map(PrCommentState::commentId).orElse(null),
                    known.map(PrCommentState::commentUrl).orElse(null), known.map(PrCommentState::bodyHash).orElse(null), run.id(),
                    run.headSha(), PrCommentStatus.FAILED, redactor.redact(e.getMessage()), attempts,
                    known.map(PrCommentState::createdAt).orElse(now), now));
        } catch (RuntimeException ignored) {
            // the original failure matters more than failing to note it
        }
    }

    private GitHubApiException redacted(GitHubApiException e) {
        String safe = redactor.redact(e.getMessage());
        return safe.equals(e.getMessage()) ? e : new GitHubApiException(e.kind(), e.httpStatus(), e.retryAfterSeconds(), safe);
    }

    private static Result notPosted(String reason) {
        return new Result(Outcome.NOT_POSTED, reason, null);
    }

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
