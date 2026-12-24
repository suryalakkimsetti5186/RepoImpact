package com.repoimpact.workflow;

import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemoryLeaseStore;
import com.repoimpact.store.InMemoryRetryStore;
import com.repoimpact.store.InMemoryWorkflowHistory;
import com.repoimpact.store.LeaseTestKit;
import com.repoimpact.workflow.RetryPipelineContract.Env;
import org.junit.jupiter.api.Test;

import java.time.Duration;

class InMemoryRetryPipelineTest {

    /** The in-memory stores share one hand-moved clock, so backoff and lease expiry pass without sleeping. */
    private static Env env() {
        LeaseTestKit.Hand clock = new LeaseTestKit.Hand();
        InMemoryLeaseStore leases = new InMemoryLeaseStore(clock);
        InMemoryAnalysisStore analyses = new InMemoryAnalysisStore(clock, new InMemoryWorkflowHistory(), leases);
        InMemoryRetryStore retries = new InMemoryRetryStore(clock, leases);
        return new Env(analyses, leases, () -> retries, () -> clock.advance(Duration.ofMinutes(11)),
                () -> clock.advance(Duration.ofMinutes(11)), key -> clock.advance(Duration.ofDays(1)));
    }

    @Test void aTransientFailureIsRecordedAsFailedWithASchedulingSummary() { RetryPipelineContract.aTransientFailureIsRecordedAsFailedWithASchedulingSummary(env()); }
    @Test void aPermanentFailureIsNeverScheduled() { RetryPipelineContract.aPermanentFailureIsNeverScheduled(env()); }
    @Test void aTransientFailureIsRetriedThroughTheLifecycleAndSucceeds() { RetryPipelineContract.aTransientFailureIsRetriedThroughTheLifecycleAndSucceeds(env()); }
    @Test void retriesStopAtTheMaximumAndTheFailureIsFinal() { RetryPipelineContract.retriesStopAtTheMaximumAndTheFailureIsFinal(env()); }
    @Test void anUnknownFailureIsRetriedOnlyWhenConfigured() { RetryPipelineContract.anUnknownFailureIsRetriedOnlyWhenConfigured(env()); }
    @Test void withRetriesDisabledTheFailureIsFinalAndNothingIsScheduled() { RetryPipelineContract.withRetriesDisabledTheFailureIsFinalAndNothingIsScheduled(env()); }
    @Test void aWorkflowCancelledWhileWaitingIsNotRetried() { RetryPipelineContract.aWorkflowCancelledWhileWaitingIsNotRetried(env()); }
    @Test void retriesScheduledBeforeARestartAreStartedByTheNewProcess() { RetryPipelineContract.retriesScheduledBeforeARestartAreStartedByTheNewProcess(env()); }
    @Test void aRetryClaimedByAProcessThatDiedIsTakenOverAndRunOnce() { RetryPipelineContract.aRetryClaimedByAProcessThatDiedIsTakenOverAndRunOnce(env()); }
    @Test void twoInstancesNeverStartTheSameRetry() { RetryPipelineContract.twoInstancesNeverStartTheSameRetry(env()); }
    @Test void aWorkerThatLostItsLeaseSchedulesNoRetry() { RetryPipelineContract.aWorkerThatLostItsLeaseSchedulesNoRetry(env()); }
    @Test void aRetryOfALeasedRunWaitsUntilTheLeaseHolderIsDone() { RetryPipelineContract.aRetryOfALeasedRunWaitsUntilTheLeaseHolderIsDone(env()); }
}
