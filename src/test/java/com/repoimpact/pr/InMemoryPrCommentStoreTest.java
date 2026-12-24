package com.repoimpact.pr;

import org.junit.jupiter.api.Test;

class InMemoryPrCommentStoreTest {

    private static PrCommentStore store() {
        return new InMemoryPrCommentStore();
    }

    @Test
    void unknownPullRequestHasNoState() {
        PrCommentStoreContract.unknownPullRequestHasNoState(store());
    }

    @Test
    void savedStateRoundTrips() {
        PrCommentStoreContract.savedStateRoundTrips(store());
    }

    @Test
    void aSecondSaveReplacesTheFirstForTheSamePullRequest() {
        PrCommentStoreContract.aSecondSaveReplacesTheFirstForTheSamePullRequest(store());
    }

    @Test
    void anOlderAnalysisCannotOverwriteANewerOne() {
        PrCommentStoreContract.anOlderAnalysisCannotOverwriteANewerOne(store());
    }

    @Test
    void pullRequestsAndRepositoriesAreKeptApart() {
        PrCommentStoreContract.pullRequestsAndRepositoriesAreKeptApart(store());
    }

    @Test
    void aFailureCanBeStoredWithoutACommentId() {
        PrCommentStoreContract.aFailureCanBeStoredWithoutACommentId(store());
    }

    @Test
    void aKnownCommentIdIsKeptWhenOnlyTheErrorChanges() {
        PrCommentStoreContract.aKnownCommentIdIsKeptWhenOnlyTheErrorChanges(store());
    }
}
