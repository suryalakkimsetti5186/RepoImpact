package com.repoimpact.store;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.function.Function;

import com.repoimpact.store.EventContract.Env;

class InMemoryEventTest {

    private static Function<Clock, Env> factory() {
        return clock -> {
            InMemoryWorkflowHistory history = new InMemoryWorkflowHistory();
            return new Env(new InMemoryAnalysisStore(clock, history), history);
        };
    }

    @Test
    void theSameEventUnderAnotherDeliveryIdReturnsTheExistingRun() {
        EventContract.theSameEventUnderAnotherDeliveryIdReturnsTheExistingRun(factory());
    }

    @Test
    void theSameDeliveryIdStillReturnsItsRunWithoutTheEventFlag() {
        EventContract.theSameDeliveryIdStillReturnsItsRunWithoutTheEventFlag(factory());
    }

    @Test
    void aDifferentCommitPullRequestOrRepositoryIsANewEvent() {
        EventContract.aDifferentCommitPullRequestOrRepositoryIsANewEvent(factory());
    }

    @Test
    void pushesAreIdentifiedByBranchAndHeadAndNeverMatchPullRequests() {
        EventContract.pushesAreIdentifiedByBranchAndHeadAndNeverMatchPullRequests(factory());
    }

    @Test
    void repositoryAndCommitCaseDoNotCreateASecondEvent() {
        EventContract.repositoryAndCommitCaseDoNotCreateASecondEvent(factory());
    }

    @Test
    void plainAcceptKeepsItsOldBehaviourAndWritesNoEventKey() {
        EventContract.plainAcceptKeepsItsOldBehaviourAndWritesNoEventKey(factory());
    }

    @Test
    void aFailedOrInterruptedDuplicateShowsItsStatusSoTheCallerCanRetry() {
        EventContract.aFailedOrInterruptedDuplicateShowsItsStatusSoTheCallerCanRetry(factory());
    }

    @Test
    void aCancelledEventIsNotRestartedByAnotherDelivery() {
        EventContract.aCancelledEventIsNotRestartedByAnotherDelivery(factory());
    }

    @Test
    void aDuplicateAddsNothingToTheHistory() {
        EventContract.aDuplicateAddsNothingToTheHistory(factory());
    }

    @Test
    void simultaneousDeliveriesOfOneEventCreateExactlyOneRun() throws Exception {
        EventContract.simultaneousDeliveriesOfOneEventCreateExactlyOneRun(factory());
    }
}
