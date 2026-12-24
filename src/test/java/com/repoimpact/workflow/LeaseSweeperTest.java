package com.repoimpact.workflow;

import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemoryLeaseStore;
import com.repoimpact.store.InMemoryTestExecutionStore;
import com.repoimpact.store.InMemoryTestImpactStore;
import com.repoimpact.store.InMemoryWorkflowHistory;
import com.repoimpact.store.LeaseKeys;
import com.repoimpact.store.LeaseTestKit.Hand;
import com.repoimpact.store.RunRequest;
import com.repoimpact.store.RunStatus;
import com.repoimpact.github.WebhookEvent;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

class LeaseSweeperTest {

    private final Hand clock = new Hand();
    private final InMemoryLeaseStore leases = new InMemoryLeaseStore(clock);
    private final InMemoryWorkflowHistory history = new InMemoryWorkflowHistory();
    private final InMemoryAnalysisStore analyses = new InMemoryAnalysisStore(clock, history, leases);

    private LeaseRecovery recovery(InMemoryAnalysisStore store) {
        return new LeaseRecovery(store, new InMemoryTestImpactStore(), new InMemoryTestExecutionStore(clock, history, leases),
                leases, new LeaseKeeper(leases, "node-b", Duration.ofSeconds(120), Duration.ofSeconds(30)),
                Duration.ofSeconds(300), clock, null);
    }

    @Test
    void aSweepInterruptsARunWhoseWorkerDiedAfterStartup() {
        long id = analyses.accept(RunRequest.from(new WebhookEvent(WebhookEvent.Kind.PULL_REQUEST, "acme/shop", "f", "a".repeat(40),
                "b".repeat(40), 3, "opened", "d1"))).runId();
        analyses.markRunning(id, new LeaseKeeper(leases, "dead", Duration.ofSeconds(120), Duration.ofSeconds(30))
                .acquire(LeaseKeys.analysis(id)).orElseThrow().lease());
        clock.advance(Duration.ofSeconds(121));

        new LeaseSweeper(recovery(analyses), Duration.ofSeconds(60)).sweep();

        assertEquals(RunStatus.INTERRUPTED, analyses.find(id).orElseThrow().status());
    }

    @Test
    void aFailingPassNeverEscapesSoTheScheduleKeepsRunning() {
        InMemoryAnalysisStore runtimeBroken = new InMemoryAnalysisStore(clock, history, leases) {
            @Override
            public java.util.List<com.repoimpact.store.RunRecord> running(int limit) {
                throw new IllegalStateException("database down");
            }
        };
        assertDoesNotThrow(new LeaseSweeper(recovery(runtimeBroken), Duration.ofSeconds(60))::sweep);
    }

    @Test
    void anIntervalOfZeroStartsNoThreadAndCloseIsHarmless() {
        LeaseSweeper sweeper = new LeaseSweeper(recovery(analyses), Duration.ZERO);
        sweeper.start();
        sweeper.close();
        sweeper.close();
    }
}
