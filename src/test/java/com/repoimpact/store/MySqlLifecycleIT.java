/*
 * GENERATED from JdbcLifecycleTest.java: the same tests, run on a real MySQL (InnoDB) instead of H2. Only the database set-up differs.
 * Part of the integration tests (run with: mvn -Pintegration clean verify). Do not edit the logic here; change the original.
 */
package com.repoimpact.store;

import com.repoimpact.it.MySqlSupport;
import com.repoimpact.it.MySqlTestKit;
import javax.sql.DataSource;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import java.time.Clock;
import java.util.function.Function;

import com.repoimpact.store.LifecycleContract.Env;

class MySqlLifecycleIT {

    /** Runs against a real MySQL (InnoDB) with the real schema.sql and JDBC code. */
    static DataSource newDatabase() {
        DataSource ds = MySqlTestKit.newDatabase();
        return ds;
    }

    private static Function<Clock, Env> factory() {
        return clock -> {
            DataSource ds = newDatabase();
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
