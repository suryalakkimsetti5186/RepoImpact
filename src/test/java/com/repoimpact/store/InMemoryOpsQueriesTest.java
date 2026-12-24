package com.repoimpact.store;

import com.repoimpact.store.OpsQueriesContract.Env;
import org.junit.jupiter.api.Test;

class InMemoryOpsQueriesTest {

    private final InMemoryWorkflowHistory history = new InMemoryWorkflowHistory();

    private Env env() {
        LeaseTestKit.Hand clock = new LeaseTestKit.Hand();
        return new Env(new InMemoryAnalysisStore(clock, history), new InMemoryTestExecutionStore(clock, history),
                new InMemoryTestImpactStore(clock), new InMemoryRetryStore(clock, null));
    }

    @Test void countsByStatusGroupEveryStoreAndAreEmptyWhenNothingExists() { OpsQueriesContract.countsByStatusGroupEveryStoreAndAreEmptyWhenNothingExists(env()); }
    @Test void activeListsPendingAndRunningOldestFirstAndIsBounded() { OpsQueriesContract.activeListsPendingAndRunningOldestFirstAndIsBounded(env()); }
    @Test void concurrentCancelsHaveExactlyOneWinnerAndOneEvent() throws Exception { OpsQueriesContract.concurrentCancelsHaveExactlyOneWinnerAndOneEvent(env(), history); }
    @Test void aCancelledRunCannotBeStartedAndARunningRunCannotBeCancelled() { OpsQueriesContract.aCancelledRunCannotBeStartedAndARunningRunCannotBeCancelled(env()); }
    @Test void aRunningExecutionIsNotCancelled() { OpsQueriesContract.aRunningExecutionIsNotCancelled(env()); }
}
