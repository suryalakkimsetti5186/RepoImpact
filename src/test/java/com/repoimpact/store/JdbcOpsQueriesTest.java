package com.repoimpact.store;

import com.repoimpact.store.OpsQueriesContract.Env;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

/** The same contract on the real JDBC code and schema.sql, on H2 in MySQL mode (not a MySQL run). */
class JdbcOpsQueriesTest {

    private JdbcDataSource ds;

    private Env env() {
        ds = JdbcLifecycleTest.newDatabase();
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
