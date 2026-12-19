package com.repoimpact.store;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.function.Function;

import com.repoimpact.store.LifecycleContract.Env;

class InMemoryLifecycleTest {

    private static Function<Clock, Env> factory() {
        return clock -> {
            InMemoryWorkflowHistory history = new InMemoryWorkflowHistory();
            return new Env(new InMemoryAnalysisStore(clock, history), new InMemoryTestExecutionStore(clock, history), history);
        };
    }

    @Test
    void aCancelledRunCannotBeCompletedFailedStartedOrRequeued() {
        LifecycleContract.aCancelledRunCannotBeCompletedFailedStartedOrRequeued(factory());
    }

    @Test
    void cancelOnlyAppliesToPendingRuns() {
        LifecycleContract.cancelOnlyAppliesToPendingRuns(factory());
    }

    @Test
    void cancellingKeepsTheReasonAndTheTime() {
        LifecycleContract.cancellingKeepsTheReasonAndTheTime(factory());
    }

    @Test
    void aRunThatRecoveryInterruptedCannotBeCompletedLate() {
        LifecycleContract.aRunThatRecoveryInterruptedCannotBeCompletedLate(factory());
    }

    @Test
    void aRefusedChangeLeavesTheReportTheStatusAndTheHistoryUntouched() {
        LifecycleContract.aRefusedChangeLeavesTheReportTheStatusAndTheHistoryUntouched(factory());
    }

    @Test
    void changingAnUnknownRunIsReportedNotIgnored() {
        LifecycleContract.changingAnUnknownRunIsReportedNotIgnored(factory());
    }

    @Test
    void everyAnalysisChangeIsRecordedInOrderWithItsTime() {
        LifecycleContract.everyAnalysisChangeIsRecordedInOrderWithItsTime(factory());
    }

    @Test
    void interruptionAndCancellationAreRecorded() {
        LifecycleContract.interruptionAndCancellationAreRecorded(factory());
    }

    @Test
    void reasonsAreRedactedAndBoundedInTheHistory() {
        LifecycleContract.reasonsAreRedactedAndBoundedInTheHistory(factory());
    }

    @Test
    void theHistoryOfOneAnalysisDoesNotIncludeAnother() {
        LifecycleContract.theHistoryOfOneAnalysisDoesNotIncludeAnother(factory());
    }

    @Test
    void aQueuedExecutionCanBeCancelledAndIsThenFinal() {
        LifecycleContract.aQueuedExecutionCanBeCancelledAndIsThenFinal(factory());
    }

    @Test
    void anExecutionThatStartedOrFinishedCannotBeCancelled() {
        LifecycleContract.anExecutionThatStartedOrFinishedCannotBeCancelled(factory());
    }

    @Test
    void everyExecutionChangeIsRecordedIncludingSupersession() {
        LifecycleContract.everyExecutionChangeIsRecordedIncludingSupersession(factory());
    }

    @Test
    void aDeclinedExecutionIsRecordedAsCreatedInItsFinalStatus() {
        LifecycleContract.aDeclinedExecutionIsRecordedAsCreatedInItsFinalStatus(factory());
    }

    @Test
    void interruptingActiveExecutionsIsRecordedPerRunAndSkipsFinishedOnes() {
        LifecycleContract.interruptingActiveExecutionsIsRecordedPerRunAndSkipsFinishedOnes(factory());
    }

    @Test
    void theAnalysisHistoryHoldsEveryKindOfRunInOrder() {
        LifecycleContract.theAnalysisHistoryHoldsEveryKindOfRunInOrder(factory());
    }
}
