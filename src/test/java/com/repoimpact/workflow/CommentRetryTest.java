package com.repoimpact.workflow;

import com.repoimpact.pr.GitHubApiException;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemoryRetryStore;
import com.repoimpact.store.LeaseTestKit;
import com.repoimpact.store.RetryKind;
import com.repoimpact.store.RetryRecord;
import com.repoimpact.store.RetryState;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** PR comment publishing with retries: only failures that may pass are repeated, and only through the scheduler. */
class CommentRetryTest {

    private final LeaseTestKit.Hand clock = new LeaseTestKit.Hand();
    private final InMemoryRetryStore store = new InMemoryRetryStore(clock, null);
    private final RetrySettings settings = RetrySettings.parse("true", "3", "30", "600", "2.0", "0", "false", "15", "300");
    private final RetryCoordinator coordinator = new RetryCoordinator(store, new RetryPolicy(settings, () -> 0), new FailureClassifier());
    private final CommentFakes.Manual executor = new CommentFakes.Manual();
    private final CommentFakes.FakePublisher publisher = new CommentFakes.FakePublisher();
    private final List<String> log = new ArrayList<>();
    private final CommentScheduler scheduler = new CommentScheduler(publisher, true, executor, log::add);
    private final RetryDispatcher dispatcher = new RetryDispatcher(store, new InMemoryAnalysisStore(clock), run -> { }, id -> null,
            scheduler::schedule, null, settings);

    CommentRetryTest() {
        scheduler.setRetries(coordinator);
    }

    private RetryRecord row() {
        return store.find(RetryKind.COMMENT, 7).orElseThrow();
    }

    private void runDue() {
        clock.advance(Duration.ofMinutes(11));
        dispatcher.dispatchDue();
        executor.runAll();
    }

    @Test
    void aTemporaryGitHubFailureIsRetriedAndASuccessEndsTheRetry() {
        publisher.apiFailure = new GitHubApiException(GitHubApiException.Kind.TEMPORARY_FAILURE, "502 from ghp_SECRET");
        scheduler.schedule(7);
        executor.runAll();
        assertEquals(RetryState.SCHEDULED, row().state());
        assertEquals(1, row().attempt());
        assertTrue(log.get(0).contains("TRANSIENT, attempt 1 of 3, retry in 30s"), log.get(0));
        assertTrue(log.stream().noneMatch(l -> l.contains("ghp_SECRET")), "no exception text in the log");

        executor.runAll();
        assertEquals(1, publisher.published.size(), "nothing is published before the backoff passed");
        dispatcher.dispatchDue();
        assertEquals(1, publisher.published.size());

        publisher.apiFailure = null;
        runDue();
        assertEquals(List.of(7L, 7L), publisher.published, "one repeat, through the scheduler's own publish");
        assertEquals(RetryState.SUCCEEDED, row().state());
        runDue();
        assertEquals(2, publisher.published.size(), "a finished retry is not repeated");
    }

    @Test
    void aPermanentGitHubFailureIsNeverRetried() {
        for (GitHubApiException.Kind kind : new GitHubApiException.Kind[] {GitHubApiException.Kind.UNAUTHORIZED, GitHubApiException.Kind.NOT_FOUND}) {
            if (kind.retryLater()) {
                continue;
            }
            publisher.apiFailure = new GitHubApiException(kind, "x");
            scheduler.schedule(7);
            executor.runAll();
            assertEquals(RetryState.NOT_RETRYABLE, row().state(), kind.name());
        }
        int before = publisher.published.size();
        runDue();
        assertEquals(before, publisher.published.size());
    }

    @Test
    void theCommentRetriesStopAtTheMaximum() {
        publisher.apiFailure = new GitHubApiException(GitHubApiException.Kind.TEMPORARY_FAILURE, "x");
        scheduler.schedule(7);
        executor.runAll();
        runDue();
        runDue();
        assertEquals(RetryState.EXHAUSTED, row().state());
        assertEquals(3, publisher.published.size());
        runDue();
        runDue();
        assertEquals(3, publisher.published.size(), "never more than the allowed attempts");
    }

    @Test
    void withCommentsSwitchedOffARetryIsCancelledAndNothingIsPublished() {
        publisher.apiFailure = new GitHubApiException(GitHubApiException.Kind.TEMPORARY_FAILURE, "x");
        scheduler.schedule(7);
        executor.runAll();
        publisher.enabled = false;
        runDue();
        assertEquals("CANCELLED: COMMENTS_DISABLED", row().reason());
        assertEquals(1, publisher.published.size());
    }

    @Test
    void withoutACoordinatorFailuresBehaveAsBefore() {
        CommentScheduler plain = new CommentScheduler(publisher, true, executor, log::add);
        publisher.apiFailure = new GitHubApiException(GitHubApiException.Kind.TEMPORARY_FAILURE, "x");
        plain.schedule(9);
        executor.runAll();
        assertTrue(store.find(RetryKind.COMMENT, 9).isEmpty());
    }
}
