package com.repoimpact.store;

import com.repoimpact.store.RetryStoreContract.Env;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * The same contract on the real JDBC code and schema.sql, on H2 in MySQL mode (not a MySQL run). Time passes by moving
 * the stored timestamps into the past, because the store takes its time from the database.
 */
class JdbcRetryStoreTest {

    static void update(JdbcDataSource ds, String sql) {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.executeUpdate(sql);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Env env() {
        JdbcDataSource ds = JdbcLifecycleTest.newDatabase();
        return new Env(new JdbcRetryStore(ds), new JdbcLeaseStore(ds),
                () -> update(ds, "UPDATE workflow_retry SET next_retry_at = TIMESTAMP '2000-01-01 00:00:00' WHERE state = 'SCHEDULED'"),
                () -> update(ds, "UPDATE workflow_retry SET updated_at = TIMESTAMP '2000-01-01 00:00:00' WHERE state = 'DISPATCHED'"),
                key -> JdbcLeaseTest.expireRow(ds, key));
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
