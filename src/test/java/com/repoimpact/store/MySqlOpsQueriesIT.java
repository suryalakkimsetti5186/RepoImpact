/*
 * GENERATED from JdbcOpsQueriesTest.java: the same tests, run on a real MySQL (InnoDB) instead of H2. Only the database set-up differs.
 * Part of the integration tests (run with: mvn -Pintegration clean verify). Do not edit the logic here; change the original.
 */
package com.repoimpact.store;

import com.repoimpact.it.MySqlSupport;
import com.repoimpact.it.MySqlTestKit;
import javax.sql.DataSource;

import com.repoimpact.store.OpsQueriesContract.Env;
import org.junit.jupiter.api.Test;

/** Runs against a real MySQL (InnoDB) with the real schema.sql and JDBC code. */
class MySqlOpsQueriesIT {

    private DataSource ds;

    private Env env() {
        ds = MySqlTestKit.newDatabase();
        return new Env(new JdbcAnalysisStore(ds), new JdbcTestExecutionStore(ds), new JdbcTestImpactStore(ds), new JdbcRetryStore(ds));
    }

    @Test void countsByStatusGroupEveryStoreAndAreEmptyWhenNothingExists() { OpsQueriesContract.countsByStatusGroupEveryStoreAndAreEmptyWhenNothingExists(env()); }
    @Test void activeListsPendingAndRunningOldestFirstAndIsBounded() { OpsQueriesContract.activeListsPendingAndRunningOldestFirstAndIsBounded(env()); }
    @Test void concurrentCancelsHaveExactlyOneWinnerAndOneEvent() throws Exception {
        Env e = env();
        OpsQueriesContract.concurrentCancelsHaveExactlyOneWinnerAndOneEvent(e, new JdbcWorkflowHistory(ds));
    }
    @Test void aCancelledRunCannotBeStartedAndARunningRunCannotBeCancelled() { OpsQueriesContract.aCancelledRunCannotBeStartedAndARunningRunCannotBeCancelled(env()); }
    @Test void aRunningExecutionIsNotCancelled() { OpsQueriesContract.aRunningExecutionIsNotCancelled(env()); }
}
