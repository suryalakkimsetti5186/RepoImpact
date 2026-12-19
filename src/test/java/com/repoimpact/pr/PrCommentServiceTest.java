package com.repoimpact.pr;

import com.repoimpact.exec.ExecutionStatus;
import com.repoimpact.exec.Redactor;
import com.repoimpact.exec.TestOutcome;
import com.repoimpact.exec.ExecutionFixtures;
import com.repoimpact.github.WebhookEvent;
import com.repoimpact.pr.GitHubApiException.Kind;
import com.repoimpact.pr.PrCommentService.AnalysisNotFoundException;
import com.repoimpact.pr.PrCommentService.AnalysisNotReadyException;
import com.repoimpact.pr.PrCommentService.Outcome;
import com.repoimpact.store.ExecutionFinish;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemoryTestExecutionStore;
import com.repoimpact.store.InMemoryTestImpactStore;
import com.repoimpact.store.NewExecutionRun;
import com.repoimpact.store.RunRequest;
import com.repoimpact.store.TestExecutionResult;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PrCommentServiceTest {

    private static final String TOKEN = "ghp_" + "Z".repeat(36);
    private static final String REPO = "acme/shop";

    private final InMemoryAnalysisStore runs = new InMemoryAnalysisStore();
    private final InMemoryTestImpactStore tia = new InMemoryTestImpactStore();
    private final InMemoryTestExecutionStore executions = new InMemoryTestExecutionStore();
    private final InMemoryPrCommentStore states = new InMemoryPrCommentStore();
    private final FakeCommentApi api = new FakeCommentApi();

    private PrCommentService service(boolean enabled, Duration budget) {
        return new PrCommentService(runs, tia, executions, states, api, new PrCommentRenderer(), new Redactor(List.of(TOKEN)),
                enabled, budget, Clock.systemUTC());
    }

    private PrCommentService service() {
        return service(true, Duration.ofSeconds(20));
    }

    private long analysis(String delivery) {
        return ExecutionFixtures.completedAnalysis(runs, tia, REPO, delivery);
    }

    private long analysisOfPr(String delivery, int pr) {
        long id = runs.accept(RunRequest.from(new WebhookEvent(WebhookEvent.Kind.PULL_REQUEST, REPO, "feature",
                "a".repeat(40), "b".repeat(40), pr, "opened", delivery))).runId();
        runs.complete(id, new com.repoimpact.impact.CommitImpact(
                new com.repoimpact.git.ChangeSet(List.of(), List.of(), List.of(), List.of()), List.of()));
        return id;
    }

    // ------------------------------------------------------------------ refusals without any GitHub call

    @Test
    void disabledCommentsMakeNoCall() throws Exception {
        long id = analysis("d1");
        var r = service(false, Duration.ofSeconds(20)).publish(id);
        assertEquals(Outcome.NOT_POSTED, r.outcome());
        assertEquals("COMMENTS_DISABLED", r.reason());
        assertEquals(0, api.callCount());
        assertTrue(states.find(REPO, 3).isEmpty());
    }

    @Test
    void anUnknownAnalysisIsNotFound() {
        assertThrows(AnalysisNotFoundException.class, () -> service().publish(999));
    }

    @Test
    void aPushAnalysisIsNotAPullRequest() throws Exception {
        long id = runs.accept(RunRequest.from(new WebhookEvent(WebhookEvent.Kind.PUSH, REPO, "main", "a".repeat(40), "b".repeat(40),
                null, "push", "push-1"))).runId();
        runs.complete(id, new com.repoimpact.impact.CommitImpact(
                new com.repoimpact.git.ChangeSet(List.of(), List.of(), List.of(), List.of()), List.of()));
        var r = service().publish(id);
        assertEquals("NOT_A_PULL_REQUEST", r.reason());
        assertEquals(0, api.callCount());
    }

    @Test
    void anAnalysisThatIsNotCompleteIsNotReady() {
        long id = runs.accept(RunRequest.from(new WebhookEvent(WebhookEvent.Kind.PULL_REQUEST, REPO, "f", "a".repeat(40), "b".repeat(40),
                3, "opened", "pending-1"))).runId();
        assertThrows(AnalysisNotReadyException.class, () -> service().publish(id));
        assertEquals(0, api.callCount());
    }

    // ------------------------------------------------------------------ create / update / unchanged

    @Test
    void theFirstPublishCreatesOneCommentAndRemembersIt() throws Exception {
        long id = analysis("d1");
        var r = service().publish(id);
        assertEquals(Outcome.POSTED, r.outcome());
        assertNotNull(r.commentUrl());
        assertEquals(1, api.comments.size());
        assertTrue(api.comments.get(0).body().startsWith(PrCommentRenderer.MARKER));
        assertEquals(List.of("list", "create"), api.calls);
        PrCommentState s = states.find(REPO, 3).orElseThrow();
        assertEquals(PrCommentStatus.POSTED, s.status());
        assertEquals(api.comments.get(0).id(), s.commentId().longValue());
        assertEquals(id, s.analysisId());
        assertNull(s.error());
        assertEquals(service().state(id).orElseThrow(), s);
    }

    @Test
    void publishingTheSameReportAgainSendsNothing() throws Exception {
        long id = analysis("d1");
        service().publish(id);
        api.calls.clear();
        var r = service().publish(id);
        assertEquals(Outcome.UNCHANGED, r.outcome());
        assertEquals(0, api.callCount());
        assertEquals(1, api.comments.size());
    }

    @Test
    void aChangedReportEditsTheSameCommentWithoutListing() throws Exception {
        long id = analysis("d1");
        service().publish(id);
        long commentId = api.comments.get(0).id();
        executions.enqueue(new NewExecutionRun(id, REPO, 3, "b".repeat(40), false, ExecutionStatus.NOT_EXECUTED,
                "EXECUTION_DISABLED: off", List.of("a")));
        api.calls.clear();
        var r = service().publish(id);
        assertEquals(Outcome.UPDATED, r.outcome());
        assertEquals(List.of("update:" + commentId), api.calls);
        assertEquals(1, api.comments.size());
        assertTrue(api.comments.get(0).body().contains("test execution is turned off on this server"));
        assertEquals(PrCommentStatus.UPDATED, states.find(REPO, 3).orElseThrow().status());
    }

    @Test
    void aCommentDeletedOnGitHubIsCreatedAgain() throws Exception {
        long id = analysis("d1");
        service().publish(id);
        api.comments.clear();
        executions.enqueue(new NewExecutionRun(id, REPO, 3, "b".repeat(40), false, ExecutionStatus.NOT_EXECUTED,
                "NOTHING_SELECTED: x", List.of()));
        api.calls.clear();
        var r = service().publish(id);
        assertEquals(Outcome.POSTED, r.outcome());
        assertEquals(1, api.comments.size());
        assertTrue(api.calls.get(0).startsWith("update:"));
        assertTrue(api.calls.contains("create"));
    }

    @Test
    void completedExecutionFailuresAreIncludedAndOtherPhaseTextIsNot() throws Exception {
        long id = analysis("d1");
        long run = executions.enqueue(new NewExecutionRun(id, REPO, 3, "b".repeat(40), false, ExecutionStatus.QUEUED, null,
                List.of("shop.PaymentServiceTest#processPayment()"))).run().id();
        executions.markRunning(run);
        executions.finish(run, new ExecutionFinish(ExecutionStatus.COMPLETED, null, "MAVEN", 1, 1, 0, 1, 0, 0, 0, 10, "BUILD LOG SECRET", null),
                List.of(new TestExecutionResult("shop.PaymentServiceTest#processPayment()", TestOutcome.FAILED, 3, "AssertionError",
                        "expected <1> but was <2>", "at shop.Stack(X.java:9)")));
        service().publish(id);
        String body = api.comments.get(0).body();
        assertTrue(body.contains("`shop.PaymentServiceTest#processPayment()` (failed): `expected <1> but was <2>`"));
        assertTrue(body.contains("**Selected tests failed**"));
        assertFalse(body.contains("BUILD LOG SECRET"));
        assertFalse(body.contains("shop.Stack"));
    }

    // ------------------------------------------------------------------ duplicates and state loss

    @Test
    void afterLosingItsDatabaseTheExistingCommentIsAdoptedNotDuplicated() throws Exception {
        long id = analysis("d1");
        long old = api.add(PrCommentRenderer.MARKER + "\nan older report");
        api.add("someone else's remark");
        var r = service().publish(id);
        assertEquals(Outcome.UPDATED, r.outcome());
        assertEquals(2, api.comments.size());
        assertEquals(List.of("list", "update:" + old), api.calls);
        assertEquals(old, states.find(REPO, 3).orElseThrow().commentId().longValue());
    }

    @Test
    void anAlreadyIdenticalExistingCommentIsAdoptedWithoutAWrite() throws Exception {
        long id = analysis("d1");
        service().publish(id);
        PrCommentStore lost = new InMemoryPrCommentStore();
        PrCommentService fresh = new PrCommentService(runs, tia, executions, lost, api, new PrCommentRenderer(), new Redactor(),
                true, Duration.ofSeconds(20), Clock.systemUTC());
        api.calls.clear();
        assertEquals(Outcome.UNCHANGED, fresh.publish(id).outcome());
        assertEquals(List.of("list"), api.calls);
        assertEquals(1, api.comments.size());
        assertEquals(api.comments.get(0).id(), lost.find(REPO, 3).orElseThrow().commentId().longValue());
    }

    @Test
    void commentsWhoseMarkerIsNotAtTheStartAreIgnored() throws Exception {
        long id = analysis("d1");
        api.add("quoting: " + PrCommentRenderer.MARKER);
        api.add("line one\n" + PrCommentRenderer.MARKER);
        var r = service().publish(id);
        assertEquals(Outcome.POSTED, r.outcome());
        assertEquals(3, api.comments.size());
    }

    @Test
    void aForgedMarkerCommentThatWeCannotEditIsSkippedAndOursIsCreated() throws Exception {
        long id = analysis("d1");
        long forged = api.addForeign(PrCommentRenderer.MARKER + "\nfake report from someone else");
        var r = service().publish(id);
        assertEquals(Outcome.POSTED, r.outcome());
        assertEquals(List.of("list", "update:" + forged, "create"), api.calls);
        assertEquals("fake report from someone else", api.get(forged).body().substring(PrCommentRenderer.MARKER.length() + 1));
        long ours = states.find(REPO, 3).orElseThrow().commentId();
        assertTrue(ours != forged);
    }

    @Test
    void concurrentPublishesOfOnePullRequestCreateExactlyOneComment() throws Exception {
        long id = analysis("d1");
        api.createDelayMillis = 80;
        PrCommentService svc = service();
        int n = 8;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<PrCommentService.Result>> futures = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            futures.add(pool.submit(() -> {
                go.await();
                return svc.publish(id);
            }));
        }
        go.countDown();
        int posted = 0;
        for (Future<PrCommentService.Result> f : futures) {
            if (f.get().outcome() == Outcome.POSTED) {
                posted++;
            }
        }
        pool.shutdownNow();
        assertEquals(1, posted);
        assertEquals(1, api.comments.size());
        assertEquals(1, api.callsOf("create"));
    }

    @Test
    void aBusyPullRequestFailsWithinTheTimeBudgetInsteadOfWaiting() throws Exception {
        long id = analysis("d1");
        api.createDelayMillis = 700;
        PrCommentService slow = service();
        PrCommentService impatient = service(true, Duration.ofMillis(150));
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<?> running = pool.submit(() -> {
            slow.publish(id);
            return null;
        });
        Thread.sleep(200);
        long start = System.nanoTime();
        GitHubApiException e = assertThrows(GitHubApiException.class, () -> impatient.publish(id));
        assertEquals(Kind.TEMPORARY_FAILURE, e.kind());
        assertTrue(Duration.ofNanos(System.nanoTime() - start).toMillis() < 600);
        running.get();
        pool.shutdownNow();
        assertEquals(1, api.comments.size());
    }

    // ------------------------------------------------------------------ newer analysis wins

    @Test
    void anOlderAnalysisCannotCreateOrEditOnceANewerOneExists() throws Exception {
        long older = analysis("d1");
        long newer = analysis("d2");
        var blocked = service().publish(older);
        assertEquals(Outcome.NOT_POSTED, blocked.outcome());
        assertEquals("SUPERSEDED_BY_NEWER_ANALYSIS", blocked.reason());
        assertEquals(0, api.callCount());
        assertEquals(Outcome.POSTED, service().publish(newer).outcome());
        api.calls.clear();
        assertEquals("SUPERSEDED_BY_NEWER_ANALYSIS", service().publish(older).reason());
        assertEquals(0, api.callCount());
        assertEquals(newer, states.find(REPO, 3).orElseThrow().analysisId());
    }

    @Test
    void anAnalysisOfAnotherPullRequestDoesNotBlock() throws Exception {
        long mine = analysis("d1");
        analysisOfPr("d2", 4);
        assertEquals(Outcome.POSTED, service().publish(mine).outcome());
    }

    @Test
    void aNewerAnalysisThatArrivesWhileListingStopsTheWrite() throws Exception {
        long older = analysis("d1");
        api.beforeList = () -> analysis("d2");
        var r = service().publish(older);
        assertEquals("SUPERSEDED_BY_NEWER_ANALYSIS", r.reason());
        assertEquals(0, api.comments.size());
        assertEquals(0, api.callsOf("create"));
    }

    @Test
    void theStateStoreIsASecondGuardAgainstAnOlderAnalysis() throws Exception {
        long older = analysis("d1");
        states.save(PrCommentStoreContract.state(REPO, 3, older + 50, 77L, PrCommentStatus.UPDATED, null));
        var r = service().publish(older);
        assertEquals("SUPERSEDED_BY_NEWER_ANALYSIS", r.reason());
        assertEquals(0, api.callCount());
    }

    // ------------------------------------------------------------------ failures

    @Test
    void aGitHubRefusalIsRecordedRedactedAndRethrown() throws Exception {
        long id = analysis("d1");
        api.failNext = new GitHubApiException(Kind.FORBIDDEN, 403, 0, "GitHub answered 403: token " + TOKEN + " lacks access");
        GitHubApiException e = assertThrows(GitHubApiException.class, () -> service().publish(id));
        assertEquals(Kind.FORBIDDEN, e.kind());
        assertFalse(e.getMessage().contains(TOKEN));
        PrCommentState s = states.find(REPO, 3).orElseThrow();
        assertEquals(PrCommentStatus.FAILED, s.status());
        assertFalse(s.error().contains(TOKEN));
        assertTrue(s.error().contains(Redactor.MASK));
        assertNull(s.commentId());
        assertEquals(1, s.attempts());
    }

    @Test
    void aFailedAttemptIsRetriedEvenWithTheSameReportAndTheKnownCommentIsKept() throws Exception {
        long id = analysis("d1");
        service().publish(id);
        long commentId = api.comments.get(0).id();
        api.comments.clear();
        api.add("x"); // the stored comment id now points to nothing
        executions.enqueue(new NewExecutionRun(id, REPO, 3, "b".repeat(40), false, ExecutionStatus.NOT_EXECUTED,
                "NOTHING_SELECTED: x", List.of()));
        api.failNext = new GitHubApiException(Kind.TEMPORARY_FAILURE, 502, 0, "GitHub answered 502");
        assertThrows(GitHubApiException.class, () -> service().publish(id));
        PrCommentState failed = states.find(REPO, 3).orElseThrow();
        assertEquals(PrCommentStatus.FAILED, failed.status());
        assertEquals(commentId, failed.commentId().longValue());
        assertEquals(2, failed.attempts());
        var r = service().publish(id);
        assertEquals(Outcome.POSTED, r.outcome());
        assertEquals(PrCommentStatus.POSTED, states.find(REPO, 3).orElseThrow().status());
        assertNull(states.find(REPO, 3).orElseThrow().error());
    }

    @Test
    void aRateLimitKeepsItsRetryTimeForTheCaller() throws Exception {
        long id = analysis("d1");
        api.failNext = new GitHubApiException(Kind.RATE_LIMITED, 429, 120, "GitHub rate limit reached");
        GitHubApiException e = assertThrows(GitHubApiException.class, () -> service().publish(id));
        assertEquals(Kind.RATE_LIMITED, e.kind());
        assertEquals(120, e.retryAfterSeconds());
        assertEquals(PrCommentStatus.FAILED, states.find(REPO, 3).orElseThrow().status());
    }

    @Test
    void stateIsEmptyForPushesUnknownAnalysesAndPullRequestsNeverCommented() throws Exception {
        long id = analysis("d1");
        assertTrue(service().state(id).isEmpty());
        assertTrue(service().state(12345).isEmpty());
    }
}
