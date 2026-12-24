/*
 * GENERATED from JdbcPrCommentStoreTest.java: the same tests, run on a real MySQL (InnoDB) instead of H2. Only the database set-up differs.
 * Part of the integration tests (run with: mvn -Pintegration clean verify). Do not edit the logic here; change the original.
 */
package com.repoimpact.pr;

import com.repoimpact.it.MySqlSupport;
import com.repoimpact.it.MySqlTestKit;
import javax.sql.DataSource;

import com.repoimpact.store.SchemaForTests;
import org.junit.jupiter.api.Test;

import java.util.UUID;

class MySqlPrCommentStoreIT {

    /** Runs against a real MySQL (InnoDB) with the real schema.sql and JDBC code. */
    private static PrCommentStore store() {
        DataSource ds = MySqlTestKit.newDatabase();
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
