/*
 * GENERATED from JdbcRetryStoreTest.java: the same tests, run on a real MySQL (InnoDB) instead of H2. Only the database set-up differs.
 * Part of the integration tests (run with: mvn -Pintegration clean verify). Do not edit the logic here; change the original.
 */
package com.repoimpact.store;

import com.repoimpact.it.MySqlSupport;
import com.repoimpact.it.MySqlTestKit;
import javax.sql.DataSource;

import com.repoimpact.store.RetryStoreContract.Env;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/** Runs against a real MySQL (InnoDB) with the real schema.sql and JDBC code. */
class MySqlRetryStoreIT {

    static void update(DataSource ds, String sql) {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.executeUpdate(sql);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Env env() {
        DataSource ds = MySqlTestKit.newDatabase();
        return new Env(new JdbcRetryStore(ds), new JdbcLeaseStore(ds),
                () -> update(ds, "UPDATE workflow_retry SET next_retry_at = TIMESTAMP '2000-01-01 00:00:00' WHERE state = 'SCHEDULED'"),
                () -> update(ds, "UPDATE workflow_retry SET updated_at = TIMESTAMP '2000-01-01 00:00:00' WHERE state = 'DISPATCHED'"),
                key -> MySqlTestKit.expireRow(ds, key));
    }

    @Test void aFailureIsRecordedWithItsCategoryAttemptAndDueTime() { RetryStoreContract.aFailureIsRecordedWithItsCategoryAttemptAndDueTime(env()); }
    @Test void aSecondFailureReplacesTheRecordInsteadOfAddingOne() { RetryStoreContract.aSecondFailureReplacesTheRecordInsteadOfAddingOne(env()); }
    @Test void aRecordThatIsNotScheduledHasNoDueTimeAndIsNeverClaimed() { RetryStoreContract.aRecordThatIsNotScheduledHasNoDueTimeAndIsNeverClaimed(env()); }
    @Test void theNextFailureContinuesFromTheAttemptInProgress() { RetryStoreContract.theNextFailureContinuesFromTheAttemptInProgress(env()); }
    @Test void aRetryIsClaimedOnlyOnceItsBackoffHasPassed() { RetryStoreContract.aRetryIsClaimedOnlyOnceItsBackoffHasPassed(env()); }
    @Test void claimingIsBoundedAndTakesTheOldestFirst() { RetryStoreContract.claimingIsBoundedAndTakesTheOldestFirst(env()); }
    @Test void aClaimThatNobodyFinishedIsReclaimedAfterTheStaleLimit() { RetryStoreContract.aClaimThatNobodyFinishedIsReclaimedAfterTheStaleLimit(env()); }
    @Test void touchKeepsALiveClaimFromGoingStale() { RetryStoreContract.touchKeepsALiveClaimFromGoingStale(env()); }
    @Test void concurrentClaimersNeverReceiveTheSameRetry() throws Exception { RetryStoreContract.concurrentClaimersNeverReceiveTheSameRetry(env()); }
    @Test void onlyAClaimedRetryCanSucceed() { RetryStoreContract.onlyAClaimedRetryCanSucceed(env()); }
    @Test void aRetryIsCancelledWhileScheduledOrRunningButNotAfterItEnded() { RetryStoreContract.aRetryIsCancelledWhileScheduledOrRunningButNotAfterItEnded(env()); }
    @Test void aRescheduledRetryWaitsAgainWithoutUsingAnAttempt() { RetryStoreContract.aRescheduledRetryWaitsAgainWithoutUsingAnAttempt(env()); }
    @Test void recordsCanBeListedByState() { RetryStoreContract.recordsCanBeListedByState(env()); }
    @Test void aRetryIsScheduledOnlyByTheCurrentLeaseOwner() { RetryStoreContract.aRetryIsScheduledOnlyByTheCurrentLeaseOwner(env()); }
    @Test void aStaleWorkerCannotScheduleARetry() { RetryStoreContract.aStaleWorkerCannotScheduleARetry(env()); }
    @Test void aLapsedLeaseCannotScheduleARetryEvenWithNoSuccessor() { RetryStoreContract.aLapsedLeaseCannotScheduleARetryEvenWithNoSuccessor(env()); }
}
