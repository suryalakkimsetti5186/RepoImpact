package com.repoimpact.pr;

import com.repoimpact.store.SchemaForTests;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.util.UUID;

class JdbcPrCommentStoreTest {

    /** Real schema.sql and JDBC code on H2 in MySQL mode: strong evidence for MySQL, but not a MySQL run. */
    private static PrCommentStore store() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        SchemaForTests.apply(ds);
        return new JdbcPrCommentStore(ds);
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
