package com.repoimpact.store;

import com.repoimpact.store.LeaseContract.Env;
import org.junit.jupiter.api.Test;

import java.time.Duration;

class InMemoryLeaseTest {

    /** Expiring moves the shared clock a day forward, so every lease of the environment runs out. */
    private static Env env() {
        LeaseTestKit.Hand clock = new LeaseTestKit.Hand();
        InMemoryWorkflowHistory history = new InMemoryWorkflowHistory();
        LeaseStore leases = new InMemoryLeaseStore(clock);
        return new Env(leases, new InMemoryAnalysisStore(clock, history, leases),
                new InMemoryTestExecutionStore(clock, history, leases), new InMemoryTestImpactStore(), history,
                key -> clock.advance(Duration.ofDays(1)));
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
