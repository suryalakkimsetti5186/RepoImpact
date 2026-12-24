package com.repoimpact.store;

import com.repoimpact.store.RetryStoreContract.Env;
import org.junit.jupiter.api.Test;

import java.time.Duration;

class InMemoryRetryStoreTest {

    /** Time only moves when told: backoff and stale claims pass by moving the shared clock. */
    private static Env env() {
        LeaseTestKit.Hand clock = new LeaseTestKit.Hand();
        LeaseStore leases = new InMemoryLeaseStore(clock);
        return new Env(new InMemoryRetryStore(clock, leases), leases, () -> clock.advance(Duration.ofMinutes(10)),
                () -> clock.advance(Duration.ofMinutes(10)), key -> clock.advance(Duration.ofDays(1)));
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
