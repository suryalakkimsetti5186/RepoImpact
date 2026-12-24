/*
 * GENERATED from JdbcLeaseTest.java: the same tests, run on a real MySQL (InnoDB) instead of H2. Only the database set-up differs.
 * Part of the integration tests (run with: mvn -Pintegration clean verify). Do not edit the logic here; change the original.
 */
package com.repoimpact.store;

import com.repoimpact.it.MySqlSupport;
import com.repoimpact.it.MySqlTestKit;
import javax.sql.DataSource;

import com.repoimpact.store.LeaseContract.Env;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/** Runs against a real MySQL (InnoDB) with the real schema.sql and JDBC code. */
class MySqlLeaseIT {

    static void expireRow(DataSource ds, String key) {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "UPDATE run_lease SET expires_at = TIMESTAMP '2000-01-01 00:00:00' WHERE lease_key = ?")) {
            ps.setString(1, key);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Env env() {
        DataSource ds = MySqlTestKit.newDatabase();
        return new Env(new JdbcLeaseStore(ds), new JdbcAnalysisStore(ds), new JdbcTestExecutionStore(ds),
                new JdbcTestImpactStore(ds), new JdbcWorkflowHistory(ds), key -> expireRow(ds, key));
    }

    @Test void aLeaseIsCreatedWithItsOwnerAndAnExpiryInTheFuture() { LeaseContract.aLeaseIsCreatedWithItsOwnerAndAnExpiryInTheFuture(env()); }
    @Test void aValidLeaseCannotBeTakenByAnotherOwner() { LeaseContract.aValidLeaseCannotBeTakenByAnotherOwner(env()); }
    @Test void anExpiredLeaseIsTakenOverAndTheOldOwnerIsLockedOut() { LeaseContract.anExpiredLeaseIsTakenOverAndTheOldOwnerIsLockedOut(env()); }
    @Test void onlyTheOwnerRenewsAndRenewalMovesTheExpiryForward() { LeaseContract.onlyTheOwnerRenewsAndRenewalMovesTheExpiryForward(env()); }
    @Test void aLapsedLeaseIsNeverRevivedByARenewal() { LeaseContract.aLapsedLeaseIsNeverRevivedByARenewal(env()); }
    @Test void releaseIsOwnerCheckedAndFreesTheKey() { LeaseContract.releaseIsOwnerCheckedAndFreesTheKey(env()); }
    @Test void leasesOfDifferentKeysDoNotInterfere() { LeaseContract.leasesOfDifferentKeysDoNotInterfere(env()); }
    @Test void aTtlOutsideTheAllowedRangeIsRefused() { LeaseContract.aTtlOutsideTheAllowedRangeIsRefused(env()); }
    @Test void concurrentClaimsOfOneKeyHaveExactlyOneWinner() throws Exception { LeaseContract.concurrentClaimsOfOneKeyHaveExactlyOneWinner(env()); }
    @Test void concurrentTakeoversOfOneExpiredLeaseHaveExactlyOneWinner() throws Exception { LeaseContract.concurrentTakeoversOfOneExpiredLeaseHaveExactlyOneWinner(env()); }
    @Test void theOwnerCanRunAnAnalysisThroughItsWholeLifecycle() { LeaseContract.theOwnerCanRunAnAnalysisThroughItsWholeLifecycle(env()); }
    @Test void aWorkerWithoutAValidLeaseCannotStartAnAnalysis() { LeaseContract.aWorkerWithoutAValidLeaseCannotStartAnAnalysis(env()); }
    @Test void aStaleWorkerCannotCompleteAnAnalysisAnotherInstanceHasRecovered() { LeaseContract.aStaleWorkerCannotCompleteAnAnalysisAnotherInstanceHasRecovered(env()); }
    @Test void aStaleWorkerCannotWriteWhileTheNewOwnerStillHoldsTheLease() { LeaseContract.aStaleWorkerCannotWriteWhileTheNewOwnerStillHoldsTheLease(env()); }
    @Test void aRefusedStaleWriteLeavesNoHistoryBehind() { LeaseContract.aRefusedStaleWriteLeavesNoHistoryBehind(env()); }
    @Test void interruptOnlyAppliesToARunningAnalysisAndIsRecorded() { LeaseContract.interruptOnlyAppliesToARunningAnalysisAndIsRecorded(env()); }
    @Test void runningListsOnlyRunningAnalysesOldestFirstAndBounded() { LeaseContract.runningListsOnlyRunningAnalysesOldestFirstAndBounded(env()); }
    @Test void aStaleWorkerCannotFinishAnExecutionAnotherInstanceHasRecovered() { LeaseContract.aStaleWorkerCannotFinishAnExecutionAnotherInstanceHasRecovered(env()); }
    @Test void aStaleWorkerCannotStartOrFinishAnExecutionWhileTheNewOwnerHoldsTheLease() { LeaseContract.aStaleWorkerCannotStartOrFinishAnExecutionWhileTheNewOwnerHoldsTheLease(env()); }
    @Test void interruptAppliesToQueuedAndRunningExecutionsOnly() { LeaseContract.interruptAppliesToQueuedAndRunningExecutionsOnly(env()); }
    @Test void aRunningTestImpactRunCanBeListedAndInterruptedOnce() { LeaseContract.aRunningTestImpactRunCanBeListedAndInterruptedOnce(env()); }
}
