/*
 * GENERATED from JdbcEventTest.java: the same tests, run on a real MySQL (InnoDB) instead of H2. Only the database set-up differs.
 * Part of the integration tests (run with: mvn -Pintegration clean verify). Do not edit the logic here; change the original.
 */
package com.repoimpact.store;

import com.repoimpact.it.MySqlSupport;
import com.repoimpact.it.MySqlTestKit;

import com.repoimpact.exec.ExecutionStatus;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.util.List;
import java.util.function.Function;

import com.repoimpact.store.EventContract.Env;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Runs against a real MySQL (InnoDB) with the real schema.sql and JDBC code. */
class MySqlEventIT {

    private static Function<Clock, Env> factory() {
        return clock -> {
            DataSource ds = MySqlTestKit.newDatabase();
            return new Env(new JdbcAnalysisStore(ds, clock), new JdbcWorkflowHistory(ds));
        };
    }

    private static long count(DataSource ds, String table) throws SQLException {
        try (Connection c = ds.getConnection(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + table)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    @Test
    void theSameEventUnderAnotherDeliveryIdReturnsTheExistingRun() {
        EventContract.theSameEventUnderAnotherDeliveryIdReturnsTheExistingRun(factory());
    }

    @Test
    void theSameDeliveryIdStillReturnsItsRunWithoutTheEventFlag() {
        EventContract.theSameDeliveryIdStillReturnsItsRunWithoutTheEventFlag(factory());
    }

    @Test
    void aDifferentCommitPullRequestOrRepositoryIsANewEvent() {
        EventContract.aDifferentCommitPullRequestOrRepositoryIsANewEvent(factory());
    }

    @Test
    void pushesAreIdentifiedByBranchAndHeadAndNeverMatchPullRequests() {
        EventContract.pushesAreIdentifiedByBranchAndHeadAndNeverMatchPullRequests(factory());
    }

    @Test
    void repositoryAndCommitCaseDoNotCreateASecondEvent() {
        EventContract.repositoryAndCommitCaseDoNotCreateASecondEvent(factory());
    }

    @Test
    void plainAcceptKeepsItsOldBehaviourAndWritesNoEventKey() {
        EventContract.plainAcceptKeepsItsOldBehaviourAndWritesNoEventKey(factory());
    }

    @Test
    void aFailedOrInterruptedDuplicateShowsItsStatusSoTheCallerCanRetry() {
        EventContract.aFailedOrInterruptedDuplicateShowsItsStatusSoTheCallerCanRetry(factory());
    }

    @Test
    void aCancelledEventIsNotRestartedByAnotherDelivery() {
        EventContract.aCancelledEventIsNotRestartedByAnotherDelivery(factory());
    }

    @Test
    void aDuplicateAddsNothingToTheHistory() {
        EventContract.aDuplicateAddsNothingToTheHistory(factory());
    }

    @Test
    void simultaneousDeliveriesOfOneEventCreateExactlyOneRun() throws Exception {
        EventContract.simultaneousDeliveriesOfOneEventCreateExactlyOneRun(factory());
    }

    @Test
    void theEventKeyAndTheHistorySurviveARestart() throws Exception {
        DataSource ds = MySqlTestKit.newDatabase();
        AcceptResult first = new JdbcAnalysisStore(ds).acceptEvent(StoreContract.pullRequest("d1"));
        new JdbcAnalysisStore(ds).markRunning(first.runId());

        // a new process: new store objects over the same database
        JdbcAnalysisStore restarted = new JdbcAnalysisStore(ds);
        AcceptResult second = restarted.acceptEvent(StoreContract.pullRequest("d2"));

        assertFalse(second.created());
        assertTrue(second.sameEvent());
        assertEquals(first.runId(), second.runId());
        assertEquals(RunStatus.RUNNING, second.status());
        assertEquals(1, count(ds, "analysis_run"));
        assertEquals(1, count(ds, "analysis_event_key"));
        assertEquals(2, new JdbcWorkflowHistory(ds).forRun(WorkflowKind.ANALYSIS, first.runId()).size());
    }

    @Test
    void aFailedRunAcceptedBeforeARestartIsStillRetriedByTheSameEventAfterIt() {
        DataSource ds = MySqlTestKit.newDatabase();
        JdbcAnalysisStore before = new JdbcAnalysisStore(ds);
        long id = before.acceptEvent(StoreContract.pullRequest("d1")).runId();
        before.fail(id, "boom");

        JdbcAnalysisStore after = new JdbcAnalysisStore(ds);
        AcceptResult dup = after.acceptEvent(StoreContract.pullRequest("d9"));
        assertEquals(RunStatus.FAILED, dup.status());
        assertTrue(after.requeue(dup.runId()));
        assertEquals(RunStatus.PENDING, after.find(id).orElseThrow().status());
    }

    @Test
    void databasesFromBeforePhase75KeepWorkingAndGetTheNewTables() throws Exception {
        DataSource ds = MySqlTestKit.newDatabase();
        JdbcAnalysisStore runs = new JdbcAnalysisStore(ds);
        JdbcTestExecutionStore executions = new JdbcTestExecutionStore(ds);
        long done = runs.accept(StoreContract.pullRequest("old-1")).runId();
        runs.complete(done, StoreContract.sampleImpact());
        long waiting = runs.accept(StoreContract.push("old-2")).runId();
        long exec = executions.enqueue(TestExecutionStoreContract.queued(done)).run().id();

        // what a Phase 7.4 database looks like: the two new tables do not exist yet
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            st.execute("DROP TABLE workflow_event");
            st.execute("DROP TABLE analysis_event_key");
        }
        MySqlSupport.applySchema(ds); // the start-up script runs again

        assertEquals(0, count(ds, "workflow_event"));
        assertEquals(RunStatus.COMPLETED, runs.find(done).orElseThrow().status());
        assertEquals(3, runs.report(done).orElseThrow().changedMethods().size());
        // old rows have no history and no event key, and every operation still works on them
        runs.markRunning(waiting);
        assertTrue(executions.markRunning(exec));
        assertTrue(executions.finish(exec, TestExecutionStoreContract.completed(), List.of()));
        assertEquals(ExecutionStatus.COMPLETED, executions.find(exec).orElseThrow().status());
        assertEquals(List.of("PENDING>RUNNING"),
                new JdbcWorkflowHistory(ds).forRun(WorkflowKind.ANALYSIS, waiting).stream()
                        .map(e -> e.fromStatus() + ">" + e.toStatus()).toList());
        assertTrue(runs.acceptEvent(StoreContract.pullRequest("new-1")).created());
    }

    @Test
    void theSchemaCreatesTheTwoNewTablesAndAnEventKeyCannotBeStoredTwice() throws Exception {
        DataSource ds = MySqlTestKit.newDatabase();
        long id = new JdbcAnalysisStore(ds).acceptEvent(StoreContract.pullRequest("d1")).runId();
        assertEquals(1, count(ds, "analysis_event_key"));
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            SQLException e = org.junit.jupiter.api.Assertions.assertThrows(SQLException.class, () -> st.execute(
                    "INSERT INTO analysis_event_key (event_key, run_id, created_at) SELECT event_key, " + id
                            + ", created_at FROM analysis_event_key"));
            assertTrue(e.getSQLState().startsWith("23"), "the unique key, not application code, rejects the second row");
        }
    }
}
