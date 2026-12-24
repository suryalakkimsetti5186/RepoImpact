package com.repoimpact.store;

import org.junit.jupiter.api.Test;

class InMemoryTestImpactStoreTest {

    @Test
    void completedResultsRoundTrip() {
        InMemoryAnalysisStore runs = new InMemoryAnalysisStore();
        InMemoryTestImpactStore store = new InMemoryTestImpactStore();
        TiaStoreContract.completedResultsRoundTrip(runs, store);
    }

    @Test
    void inheritedAndDisabledTestsKeepTheirDetails() {
        InMemoryAnalysisStore runs = new InMemoryAnalysisStore();
        InMemoryTestImpactStore store = new InMemoryTestImpactStore();
        TiaStoreContract.inheritedAndDisabledTestsKeepTheirDetails(runs, store);
    }

    @Test
    void recomputingReplacesEveryRowWithoutDuplicates() {
        InMemoryAnalysisStore runs = new InMemoryAnalysisStore();
        InMemoryTestImpactStore store = new InMemoryTestImpactStore();
        TiaStoreContract.recomputingReplacesEveryRowWithoutDuplicates(runs, store);
    }

    @Test
    void failureIsRecordedAndEarlierResultsSurviveUntilReplaced() {
        InMemoryAnalysisStore runs = new InMemoryAnalysisStore();
        InMemoryTestImpactStore store = new InMemoryTestImpactStore();
        TiaStoreContract.failureIsRecordedAndEarlierResultsSurviveUntilReplaced(runs, store);
    }

    @Test
    void failureWithoutAnEarlierRunCreatesTheState() {
        InMemoryAnalysisStore runs = new InMemoryAnalysisStore();
        InMemoryTestImpactStore store = new InMemoryTestImpactStore();
        TiaStoreContract.failureWithoutAnEarlierRunCreatesTheState(runs, store);
    }

    @Test
    void resultsBelongToTheirOwnAnalysis() {
        InMemoryAnalysisStore runs = new InMemoryAnalysisStore();
        InMemoryTestImpactStore store = new InMemoryTestImpactStore();
        TiaStoreContract.resultsBelongToTheirOwnAnalysis(runs, store);
    }

    @Test
    void anEmptyReportIsStoredAsCompleted() {
        InMemoryAnalysisStore runs = new InMemoryAnalysisStore();
        InMemoryTestImpactStore store = new InMemoryTestImpactStore();
        TiaStoreContract.anEmptyReportIsStoredAsCompleted(runs, store);
    }

    @Test
    void unknownAnalysesAreEmpty() {
        TiaStoreContract.unknownAnalysesAreEmpty(new InMemoryTestImpactStore());
    }
}
