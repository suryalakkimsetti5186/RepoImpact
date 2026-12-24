/*
 * GENERATED from JdbcTestExecutionStoreTest.java: the same tests, run on a real MySQL (InnoDB) instead of H2. Only the database set-up differs.
 * Part of the integration tests (run with: mvn -Pintegration clean verify). Do not edit the logic here; change the original.
 */
package com.repoimpact.store;

import com.repoimpact.it.MySqlSupport;
import com.repoimpact.it.MySqlTestKit;
import javax.sql.DataSource;

import org.junit.jupiter.api.Test;

import java.util.UUID;

class MySqlTestExecutionStoreIT {

    private record Fixture(AnalysisStore runs, TestExecutionStore store) {
    }

    /** Runs against a real MySQL (InnoDB) with the real schema.sql and JDBC code. */
    private static Fixture fixture() {
        DataSource ds = MySqlTestKit.newDatabase();
        return new Fixture(new JdbcAnalysisStore(ds), new JdbcTestExecutionStore(ds));
    }

    @Test
    void queuedRunRoundTripsThroughItsLifecycle() {
        Fixture f = fixture();
        TestExecutionStoreContract.queuedRunRoundTripsThroughItsLifecycle(f.runs, f.store);
    }

    @Test
    void anActiveRunIsReturnedInsteadOfCreatingAnother() {
        Fixture f = fixture();
        TestExecutionStoreContract.anActiveRunIsReturnedInsteadOfCreatingAnother(f.runs, f.store);
    }

    @Test
    void aRerunSupersedesEarlierRunsButKeepsTheirResults() {
        Fixture f = fixture();
        TestExecutionStoreContract.aRerunSupersedesEarlierRunsButKeepsTheirResults(f.runs, f.store);
    }

    @Test
    void aFinalStatusIsNeverOverwritten() {
        Fixture f = fixture();
        TestExecutionStoreContract.aFinalStatusIsNeverOverwritten(f.runs, f.store);
    }

    @Test
    void aRunCanFinishStraightFromQueued() {
        Fixture f = fixture();
        TestExecutionStoreContract.aRunCanFinishStraightFromQueued(f.runs, f.store);
    }

    @Test
    void aRunDecidedWithoutExecutionIsStoredAsFinished() {
        Fixture f = fixture();
        TestExecutionStoreContract.aRunDecidedWithoutExecutionIsStoredAsFinished(f.runs, f.store);
    }

    @Test
    void resultsPageAndFilter() {
        Fixture f = fixture();
        TestExecutionStoreContract.resultsPageAndFilter(f.runs, f.store);
    }

    @Test
    void failureDetailsRoundTrip() {
        Fixture f = fixture();
        TestExecutionStoreContract.failureDetailsRoundTrip(f.runs, f.store);
    }

    @Test
    void pushRunsHaveNoPullRequestNumber() {
        Fixture f = fixture();
        TestExecutionStoreContract.pushRunsHaveNoPullRequestNumber(f.runs, f.store);
    }

    @Test
    void interruptActiveMarksOnlyQueuedAndRunningRuns() {
        Fixture f = fixture();
        TestExecutionStoreContract.interruptActiveMarksOnlyQueuedAndRunningRuns(f.runs, f.store);
    }

    @Test
    void runsBelongToTheirOwnAnalysis() {
        Fixture f = fixture();
        TestExecutionStoreContract.runsBelongToTheirOwnAnalysis(f.runs, f.store);
    }

    @Test
    void concurrentRequestsCreateExactlyOneActiveRun() throws Exception {
        Fixture f = fixture();
        TestExecutionStoreContract.concurrentRequestsCreateExactlyOneActiveRun(f.runs, f.store);
    }

    @Test
    void unknownIdsAreEmpty() {
        TestExecutionStoreContract.unknownIdsAreEmpty(fixture().store);
    }
}
