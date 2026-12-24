package com.repoimpact.workflow;

import com.repoimpact.pr.GitHubApiException;
import com.repoimpact.pr.PrCommentService;
<<<<<<< HEAD
import com.repoimpact.store.RetryDecision;
import com.repoimpact.store.RetryKind;
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/**
 * Publishes pull request comments in the background, only when {@code auto-comment} is on. It is separate from test
 * execution on purpose: a slow or failing GitHub never delays a run, and a stored result is never touched by a comment
 * failure.
 *
 * <p>Scheduling is cheap and never blocks the caller: the publish itself runs on the scheduler's own executor. Requests
 * for an analysis that is already waiting in the queue are coalesced into one, and the publisher reads the freshest
 * stored state when it runs. Whether the text changed, and whether a newer analysis has replaced this one, is decided by
 * {@link PrCommentService}, which skips an unchanged body and never posts for a superseded analysis, so repeating a
 * request is always safe. A failed attempt is recorded by the service; nothing is retried here. The 7.4d reconciler
 * handles comments that never got an attempt.
 */
public class CommentScheduler implements AutoCloseable {

    /** What the scheduler needs from the comment service. */
    public interface Publisher {
        boolean enabled();

        PrCommentService.Result publish(long analysisId) throws GitHubApiException;
    }

    public enum Scheduled {
        /** A publish was queued. */
        QUEUED,
        /** One was already waiting for this analysis; it will see the latest state. */
        COALESCED,
        /** {@code auto-comment} is off, or comments are not enabled in the 7.3 settings. */
        DISABLED,
        /** The comment executor is full; the result stays stored and can be published manually. */
        REJECTED
    }

    private final Publisher publisher;
    private final boolean autoComment;
    private final Executor executor;
    private final Consumer<String> log;
    private final Set<Long> waiting = ConcurrentHashMap.newKeySet();
    private final java.util.concurrent.ExecutorService owned;

    public CommentScheduler(Publisher publisher, boolean autoComment, Executor executor, Consumer<String> log) {
        this(publisher, autoComment, executor, log, null);
    }

    /** A scheduler with its own single daemon worker and a bounded queue, so comments never share a thread with analysis. */
    public static CommentScheduler withOwnWorker(Publisher publisher, boolean autoComment, int queueCapacity,
                                                 Consumer<String> log) {
        java.util.concurrent.ThreadPoolExecutor pool = new java.util.concurrent.ThreadPoolExecutor(1, 1, 0,
                java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.ArrayBlockingQueue<>(Math.max(1, queueCapacity)),
                r -> {
                    Thread t = new Thread(r, "pr-comments");
                    t.setDaemon(true);
                    return t;
                });
        return new CommentScheduler(publisher, autoComment, pool, log, pool);
    }

    private CommentScheduler(Publisher publisher, boolean autoComment, Executor executor, Consumer<String> log,
                             java.util.concurrent.ExecutorService owned) {
        this.owned = owned;
        this.publisher = publisher;
        this.autoComment = autoComment;
        this.executor = executor;
        this.log = log == null ? m -> {
        } : log;
    }

    public Scheduled schedule(long analysisId) {
        if (!autoComment || !publisher.enabled()) {
            return Scheduled.DISABLED;
        }
        if (!waiting.add(analysisId)) {
            return Scheduled.COALESCED;
        }
        try {
            executor.execute(() -> publish(analysisId));
            return Scheduled.QUEUED;
        } catch (RejectedExecutionException e) {
            waiting.remove(analysisId);
            log.accept("Comment for analysis " + analysisId + " was not scheduled: the comment queue is full");
            return Scheduled.REJECTED;
        }
    }

<<<<<<< HEAD
    private volatile RetryCoordinator retries;

    /**
     * Turns on bounded retries for comments that failed in a way that may pass later (rate limit, 5xx, timeouts). Publishing
     * is idempotent, so a repeat never posts a second comment; failures that cannot pass (no token, no permission, not found)
     * are recorded as not retryable.
     */
    public void setRetries(RetryCoordinator retries) {
        this.retries = retries;
    }

    private void publish(long analysisId) {
        waiting.remove(analysisId); // later changes queue a new publish instead of being lost
        RetryCoordinator coordinator = retries;
        try {
            publisher.publish(analysisId);
            if (coordinator != null) {
                coordinator.succeeded(RetryKind.COMMENT, analysisId);
            }
        } catch (GitHubApiException e) {
            String note = "";
            if (coordinator != null) {
                RetryDecision decision = coordinator.plan(RetryKind.COMMENT, analysisId, e.kind());
                coordinator.commit(RetryKind.COMMENT, analysisId, decision, null);
                note = ", " + decision.summary();
            }
            log.accept("Comment for analysis " + analysisId + " failed (" + e.kind() + note + ")");
        } catch (RuntimeException e) {
            String note = "";
            if (coordinator != null) {
                RetryDecision decision = coordinator.plan(RetryKind.COMMENT, analysisId, e);
                coordinator.commit(RetryKind.COMMENT, analysisId, decision, null);
                note = ", " + decision.summary();
            }
            log.accept("Comment for analysis " + analysisId + " failed (" + e.getClass().getSimpleName() + note + ")");
=======
    private void publish(long analysisId) {
        waiting.remove(analysisId); // later changes queue a new publish instead of being lost
        try {
            publisher.publish(analysisId);
        } catch (GitHubApiException e) {
            log.accept("Comment for analysis " + analysisId + " failed (" + e.kind() + ")");
        } catch (RuntimeException e) {
            log.accept("Comment for analysis " + analysisId + " failed (" + e.getClass().getSimpleName() + ")");
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
        }
    }

    @Override
    public void close() {
        if (owned != null) {
            owned.shutdown();
        }
    }
}
