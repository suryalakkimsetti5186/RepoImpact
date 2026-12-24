package com.repoimpact.store;

import org.junit.jupiter.api.Test;
import org.h2.jdbcx.JdbcDataSource;

import java.util.UUID;

class JdbcTestExecutionStoreTest {

    private record Fixture(AnalysisStore runs, TestExecutionStore store) {
    }

    /** Real schema.sql and JDBC code on H2 in MySQL mode: strong evidence for MySQL, but not a MySQL run. */
    private static Fixture fixture() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        JdbcAnalysisStoreTest.applySchema(ds);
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
