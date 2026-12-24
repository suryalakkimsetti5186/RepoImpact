package com.repoimpact.store;

import org.junit.jupiter.api.Test;

class InMemoryAnalysisStoreTest {

    @Test
    void acceptCreatesAPendingRunOnce() {
        StoreContract.acceptCreatesAPendingRunOnce(new InMemoryAnalysisStore());
    }

    @Test
    void pushRunsKeepNullBaseAndPrNumber() {
        StoreContract.pushRunsKeepNullBaseAndPrNumber(new InMemoryAnalysisStore());
    }

    @Test
    void lifecycleEndsInCompleted() {
        StoreContract.lifecycleEndsInCompleted(new InMemoryAnalysisStore());
    }

    @Test
    void reportKeepsChangedMethodsAndEveryConfidenceLevel() {
        StoreContract.reportKeepsChangedMethodsAndEveryConfidenceLevel(new InMemoryAnalysisStore());
    }

    @Test
    void failureKeepsTheReason() {
        StoreContract.failureKeepsTheReason(new InMemoryAnalysisStore());
    }

    @Test
    void requeueOnlyAppliesToFailedRunsAndRerunReplacesTheReport() {
        StoreContract.requeueOnlyAppliesToFailedRunsAndRerunReplacesTheReport(new InMemoryAnalysisStore());
    }

    @Test
    void recentListsNewestFirstAndFiltersByRepository() {
        StoreContract.recentListsNewestFirstAndFiltersByRepository(new InMemoryAnalysisStore());
    }

    @Test
    void unknownRunsAreEmpty() {
        StoreContract.unknownRunsAreEmpty(new InMemoryAnalysisStore());
    }
}
