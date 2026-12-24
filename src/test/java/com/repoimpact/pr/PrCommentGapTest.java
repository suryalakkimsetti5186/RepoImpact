package com.repoimpact.pr;

import com.repoimpact.exec.Redactor;
import com.repoimpact.github.WebhookEvent;
import com.repoimpact.pr.PrCommentService.Gap;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemoryTestExecutionStore;
import com.repoimpact.store.InMemoryTestImpactStore;
import com.repoimpact.store.RunRequest;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@code PrCommentService.gap} decides from stored state only and never calls GitHub. */
class PrCommentGapTest {

    private static final String REPO = "acme/shop";

    private final InMemoryAnalysisStore runs = new InMemoryAnalysisStore();
    private final InMemoryTestImpactStore tia = new InMemoryTestImpactStore();
    private final InMemoryTestExecutionStore executions = new InMemoryTestExecutionStore();
    private final InMemoryPrCommentStore states = new InMemoryPrCommentStore();
    private final FakeCommentApi api = new FakeCommentApi();

    private PrCommentService service(boolean enabled) {
        return new PrCommentService(runs, tia, executions, states, api, new PrCommentRenderer(), new Redactor(), enabled,
                Duration.ofSeconds(20), Clock.systemUTC());
    }

    private long pr(String delivery, int number) {
        long id = runs.accept(RunRequest.from(new WebhookEvent(WebhookEvent.Kind.PULL_REQUEST, REPO, "f", "a".repeat(40),
                "b".repeat(40), number, "opened", delivery))).runId();
        runs.complete(id, new com.repoimpact.impact.CommitImpact(
                new com.repoimpact.git.ChangeSet(List.of(), List.of(), List.of(), List.of()), List.of()));
        return id;
    }

    @Test
    void aPullRequestNeverCommentedIsMissingAndNothingIsSent() {
        long id = pr("d1", 3);
        assertEquals(Gap.MISSING, service(true).gap(id).gap());
        assertEquals(0, api.callCount());
    }

    @Test
    void afterAPostTheCommentIsUpToDateUntilTheResultsChange() throws Exception {
        long id = pr("d1", 3);
        PrCommentService s = service(true);
        s.publish(id);
        assertEquals(Gap.UP_TO_DATE, s.gap(id).gap());
        executions.enqueue(new com.repoimpact.store.NewExecutionRun(id, REPO, 3, "b".repeat(40), false,
                com.repoimpact.exec.ExecutionStatus.NOT_EXECUTED, "QUEUE_FULL: x", List.of("t")));
        assertEquals(Gap.OUTDATED, s.gap(id).gap());
        long calls = api.callCount();
        s.gap(id);
        assertEquals(calls, api.callCount(), "gap() made no call");
    }

    @Test
    void aFailedLastAttemptIsReportedWithItsAttemptCount() throws Exception {
        long id = pr("d1", 3);
        PrCommentService s = service(true);
        api.failNext = new GitHubApiException(GitHubApiException.Kind.TEMPORARY_FAILURE, "down");
        try {
            s.publish(id);
        } catch (GitHubApiException expected) {
            // recorded as FAILED
        }
        PrCommentService.GapReport g = s.gap(id);
        assertEquals(Gap.LAST_ATTEMPT_FAILED, g.gap());
        assertEquals(1, g.attempts());
    }

    @Test
    void disabledSupersededUnknownAndPushAnalysesAreNotApplicable() {
        long old = pr("d1", 3);
        pr("d2", 3);
        assertEquals(Gap.NOT_APPLICABLE, service(false).gap(old).gap());
        assertEquals(Gap.NOT_APPLICABLE, service(true).gap(old).gap());
        assertEquals(Gap.NOT_APPLICABLE, service(true).gap(999).gap());
        long push = runs.accept(RunRequest.from(new WebhookEvent(WebhookEvent.Kind.PUSH, REPO, "main", "a".repeat(40),
                "b".repeat(40), null, "push", "p1"))).runId();
        runs.complete(push, new com.repoimpact.impact.CommitImpact(
                new com.repoimpact.git.ChangeSet(List.of(), List.of(), List.of(), List.of()), List.of()));
        assertEquals(Gap.NOT_APPLICABLE, service(true).gap(push).gap());
    }

    @Test
    void anAnalysisThatIsNotCompletedIsNotApplicable() {
        long id = runs.accept(RunRequest.from(new WebhookEvent(WebhookEvent.Kind.PULL_REQUEST, REPO, "f", "a".repeat(40),
                "b".repeat(40), 3, "opened", "x"))).runId();
        assertEquals(Gap.NOT_APPLICABLE, service(true).gap(id).gap());
        assertTrue(api.calls.isEmpty());
    }
}
