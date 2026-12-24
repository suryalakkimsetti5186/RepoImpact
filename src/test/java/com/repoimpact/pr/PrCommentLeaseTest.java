package com.repoimpact.pr;

import com.repoimpact.exec.ExecutionFixtures;
import com.repoimpact.exec.Redactor;
import com.repoimpact.pr.GitHubApiException.Kind;
import com.repoimpact.pr.PrCommentService.Outcome;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemoryLeaseStore;
import com.repoimpact.store.InMemoryTestExecutionStore;
import com.repoimpact.store.InMemoryTestImpactStore;
import com.repoimpact.store.LeaseKeys;
import com.repoimpact.workflow.LeaseKeeper;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 7.5b: the per-pull-request comment lock is a database lease, so a second instance cannot publish a competing
 * update. Both "instances" here share one lease store inside one JVM; a real two-process run is not simulated.
 */
class PrCommentLeaseTest {

    private static final String REPO = "acme/shop";

    private final InMemoryAnalysisStore runs = new InMemoryAnalysisStore();
    private final InMemoryTestImpactStore tia = new InMemoryTestImpactStore();
    private final InMemoryTestExecutionStore executions = new InMemoryTestExecutionStore();
    private final InMemoryPrCommentStore states = new InMemoryPrCommentStore();
    private final FakeCommentApi api = new FakeCommentApi();
    private final InMemoryLeaseStore leases = new InMemoryLeaseStore();

    private LeaseKeeper keeper(String instance) {
        return new LeaseKeeper(leases, instance, Duration.ofSeconds(120), Duration.ofSeconds(30));
    }

    private PrCommentService service(LeaseKeeper keeper, Duration budget) {
        PrCommentService s = new PrCommentService(runs, tia, executions, states, api, new PrCommentRenderer(),
                new Redactor(List.of()), true, budget, Clock.systemUTC());
        s.commentLocks(keeper);
        return s;
    }

    private long analysis(String delivery) {
        return ExecutionFixtures.completedAnalysis(runs, tia, REPO, delivery);
    }

    @Test
    void aCommentLeaseHeldByAnotherInstanceBlocksPublishingAndNothingIsPosted() throws Exception {
        long id = analysis("d1");
        LeaseKeeper other = keeper("node-b");
        LeaseKeeper.Held held = other.acquire(LeaseKeys.comment(REPO, 3)).orElseThrow();
        PrCommentService mine = service(keeper("node-a"), Duration.ofMillis(60));
        AtomicInteger waits = new AtomicInteger();
        mine.pauseWith(ms -> waits.incrementAndGet());

        GitHubApiException e = assertThrows(GitHubApiException.class, () -> mine.publish(id));
        assertEquals(Kind.TEMPORARY_FAILURE, e.kind());
        assertTrue(waits.get() > 0, "it waited for the lease before giving up");
        assertEquals(0, api.callCount(), "no GitHub call without the lock");
        assertTrue(states.find(REPO, 3).isEmpty());
        assertTrue(leases.isHeld(held.lease()), "the other instance keeps its lease");
    }

    @Test
    void publishingProceedsAsSoonAsTheOtherInstanceReleasesTheLease() throws Exception {
        long id = analysis("d1");
        LeaseKeeper.Held held = keeper("node-b").acquire(LeaseKeys.comment(REPO, 3)).orElseThrow();
        PrCommentService mine = service(keeper("node-a"), Duration.ofSeconds(20));
        mine.pauseWith(ms -> held.close());

        assertEquals(Outcome.POSTED, mine.publish(id).outcome());
        assertEquals(1, api.callsOf("create"));
    }

    @Test
    void aCrashedInstancesCommentLeaseExpiresAndNoLongerBlocks() throws Exception {
        long id = analysis("d1");
        com.repoimpact.store.LeaseTestKit.Hand clock = new com.repoimpact.store.LeaseTestKit.Hand();
        InMemoryLeaseStore shared = new InMemoryLeaseStore(clock);
        new LeaseKeeper(shared, "dead", Duration.ofSeconds(120), Duration.ofSeconds(30))
                .acquire(LeaseKeys.comment(REPO, 3)).orElseThrow(); // never released: the instance died
        PrCommentService mine = service(new LeaseKeeper(shared, "node-a", Duration.ofSeconds(120), Duration.ofSeconds(30)),
                Duration.ofSeconds(20));
        mine.pauseWith(ms -> clock.advance(Duration.ofSeconds(130)));

        assertEquals(Outcome.POSTED, mine.publish(id).outcome());
    }

    @Test
    void theCommentLeaseIsReleasedAfterPublishing() throws Exception {
        long id = analysis("d1");
        PrCommentService mine = service(keeper("node-a"), Duration.ofSeconds(20));
        assertEquals(Outcome.POSTED, mine.publish(id).outcome());
        assertTrue(leases.find(LeaseKeys.comment(REPO, 3)).isEmpty());
        assertTrue(keeper("node-b").acquire(LeaseKeys.comment(REPO, 3)).isPresent());
    }

    @Test
    void theLeaseOfOnePullRequestDoesNotBlockAnother() throws Exception {
        long id = analysis("d1");
        keeper("node-b").acquire(LeaseKeys.comment(REPO, 99)).orElseThrow();
        PrCommentService mine = service(keeper("node-a"), Duration.ofSeconds(20));
        assertEquals(Outcome.POSTED, mine.publish(id).outcome());
    }

    @Test
    void twoInstancesPublishingTheSamePullRequestCreateExactlyOneComment() throws Exception {
        long id = analysis("d1");
        api.createDelayMillis = 80;
        PrCommentService a = service(keeper("node-a"), Duration.ofSeconds(20));
        PrCommentService b = service(keeper("node-b"), Duration.ofSeconds(20));
        ExecutorService pool = Executors.newFixedThreadPool(6);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<PrCommentService.Result>> futures = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            PrCommentService svc = i % 2 == 0 ? a : b;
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
        assertEquals(1, api.callsOf("create"));
        assertEquals(1, api.comments.size());
    }

    @Test
    void withoutAKeeperThePublisherBehavesAsBefore() throws Exception {
        long id = analysis("d1");
        PrCommentService plain = new PrCommentService(runs, tia, executions, states, api, new PrCommentRenderer(),
                new Redactor(List.of()), true, Duration.ofSeconds(20), Clock.systemUTC());
        assertEquals(Outcome.POSTED, plain.publish(id).outcome());
        assertTrue(leases.find(LeaseKeys.comment(REPO, 3)).isEmpty());
    }
}
