package com.repoimpact.store;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import java.time.Clock;
import java.util.function.Function;

import com.repoimpact.store.LifecycleContract.Env;

class JdbcLifecycleTest {

    /** Real schema.sql and JDBC code on H2 in MySQL mode: strong evidence for MySQL, but not a MySQL run. */
    static JdbcDataSource newDatabase() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        JdbcAnalysisStoreTest.applySchema(ds);
        return ds;
    }

    private static Function<Clock, Env> factory() {
        return clock -> {
            JdbcDataSource ds = newDatabase();
            return new Env(new JdbcAnalysisStore(ds, clock), new JdbcTestExecutionStore(ds, clock), new JdbcWorkflowHistory(ds));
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
