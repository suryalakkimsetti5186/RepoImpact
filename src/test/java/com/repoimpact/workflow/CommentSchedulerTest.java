package com.repoimpact.workflow;

import com.repoimpact.pr.GitHubApiException;
import com.repoimpact.pr.PrCommentService;
import com.repoimpact.workflow.CommentScheduler.Scheduled;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CommentSchedulerTest {

    final CommentFakes.Manual executor = new CommentFakes.Manual();
    final CommentFakes.FakePublisher publisher = new CommentFakes.FakePublisher();
    final List<String> log = new ArrayList<>();

    private CommentScheduler scheduler(boolean autoComment) {
        return new CommentScheduler(publisher, autoComment, executor, log::add);
    }

    @Test
    void nothingIsPublishedWhenAutoCommentIsOff() {
        assertEquals(Scheduled.DISABLED, scheduler(false).schedule(1));
        assertTrue(executor.tasks.isEmpty());
        assertTrue(publisher.published.isEmpty());
    }

    @Test
    void nothingIsPublishedWhenCommentsAreNotEnabledInTheGitHubSettings() {
        publisher.enabled = false;
        assertEquals(Scheduled.DISABLED, scheduler(true).schedule(1));
        assertTrue(executor.tasks.isEmpty());
    }

    @Test
    void schedulingReturnsAtOnceAndPublishesInTheBackground() {
        CommentScheduler s = scheduler(true);
        assertEquals(Scheduled.QUEUED, s.schedule(7));
        assertTrue(publisher.published.isEmpty(), "the caller's thread did not publish");
        executor.runAll();
        assertEquals(List.of(7L), publisher.published);
    }

    @Test
    void repeatedRequestsForAnAnalysisThatIsStillWaitingAreCoalesced() {
        CommentScheduler s = scheduler(true);
        assertEquals(Scheduled.QUEUED, s.schedule(7));
        assertEquals(Scheduled.COALESCED, s.schedule(7));
        assertEquals(Scheduled.COALESCED, s.schedule(7));
        assertEquals(Scheduled.QUEUED, s.schedule(8));
        executor.runAll();
        assertEquals(List.of(7L, 8L), publisher.published, "one publish per analysis");
    }

    @Test
    void aChangeAfterThePublishStartedQueuesANewPublish() {
        CommentScheduler s = scheduler(true);
        s.schedule(7);
        executor.runAll();
        assertEquals(Scheduled.QUEUED, s.schedule(7), "the final report follows the queued one");
        executor.runAll();
        assertEquals(List.of(7L, 7L), publisher.published);
    }

    @Test
    void aFullCommentQueueIsReportedAndDoesNotBlockLaterRequests() {
        CommentScheduler s = scheduler(true);
        executor.full = true;
        assertEquals(Scheduled.REJECTED, s.schedule(7));
        assertTrue(log.get(0).contains("not scheduled"));
        executor.full = false;
        assertEquals(Scheduled.QUEUED, s.schedule(7), "the rejection did not leave the analysis marked as waiting");
    }

    @Test
    void aGitHubFailureIsContainedAndLoggedWithoutItsMessage() {
        publisher.apiFailure = new GitHubApiException(GitHubApiException.Kind.TEMPORARY_FAILURE, "secret-token-123 leaked in message");
        CommentScheduler s = scheduler(true);
        s.schedule(7);
        executor.runAll(); // must not throw
        assertEquals(1, log.size());
        assertTrue(log.get(0).contains("TEMPORARY_FAILURE"));
        assertFalse(log.get(0).contains("secret-token-123"));
        assertEquals(Scheduled.QUEUED, s.schedule(7), "a failed attempt does not block the next one");
    }

    @Test
    void anUnexpectedFailureIsContainedToo() {
        publisher.runtimeFailure = new IllegalStateException("secret-token-123");
        CommentScheduler s = scheduler(true);
        s.schedule(7);
        executor.runAll();
        assertTrue(log.get(0).contains("IllegalStateException"));
        assertFalse(log.get(0).contains("secret-token-123"));
    }

    @Test
    void theOwnWorkerPublishesOnAnotherThread() throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        String[] thread = new String[1];
        CommentScheduler.Publisher p = new CommentScheduler.Publisher() {
            @Override
            public boolean enabled() {
                return true;
            }

            @Override
            public PrCommentService.Result publish(long id) {
                thread[0] = Thread.currentThread().getName();
                done.countDown();
                return null;
            }
        };
        try (CommentScheduler s = CommentScheduler.withOwnWorker(p, true, 5, log::add)) {
            assertEquals(Scheduled.QUEUED, s.schedule(1));
            assertTrue(done.await(5, TimeUnit.SECONDS));
        }
        assertEquals("pr-comments", thread[0]);
    }
}
