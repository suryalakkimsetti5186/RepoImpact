package com.repoimpact.workflow;

import com.repoimpact.store.JdbcAnalysisStore;
import com.repoimpact.store.JdbcLeaseStore;
import com.repoimpact.store.JdbcRetryStore;
import com.repoimpact.workflow.RetryPipelineContract.Env;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * The same end-to-end retry scenarios on the real JDBC stores and schema.sql, on H2 in MySQL mode (not a MySQL run).
 * Every {@code retries()} call opens a new store over the same database, which is what a restart looks like.
 */
class JdbcRetryPipelineTest {

    private static void update(JdbcDataSource ds, String sql) {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.executeUpdate(sql);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void expireLease(JdbcDataSource ds, String key) {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("UPDATE run_lease SET expires_at = TIMESTAMP '2000-01-01 00:00:00' WHERE lease_key = ?")) {
            ps.setString(1, key);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Env env() {
        JdbcDataSource ds = com.repoimpact.store.JdbcDatabases.newDatabase();
        return new Env(new JdbcAnalysisStore(ds), new JdbcLeaseStore(ds), () -> new JdbcRetryStore(ds),
                () -> update(ds, "UPDATE workflow_retry SET next_retry_at = TIMESTAMP '2000-01-01 00:00:00' WHERE state = 'SCHEDULED'"),
                () -> update(ds, "UPDATE workflow_retry SET updated_at = TIMESTAMP '2000-01-01 00:00:00' WHERE state = 'DISPATCHED'"),
                key -> expireLease(ds, key));
    }

    @Test void aTransientFailureIsRecordedAsFailedWithASchedulingSummary() { RetryPipelineContract.aTransientFailureIsRecordedAsFailedWithASchedulingSummary(env()); }
    @Test void aPermanentFailureIsNeverScheduled() { RetryPipelineContract.aPermanentFailureIsNeverScheduled(env()); }
    @Test void aTransientFailureIsRetriedThroughTheLifecycleAndSucceeds() { RetryPipelineContract.aTransientFailureIsRetriedThroughTheLifecycleAndSucceeds(env()); }
    @Test void retriesStopAtTheMaximumAndTheFailureIsFinal() { RetryPipelineContract.retriesStopAtTheMaximumAndTheFailureIsFinal(env()); }
    @Test void anUnknownFailureIsRetriedOnlyWhenConfigured() { RetryPipelineContract.anUnknownFailureIsRetriedOnlyWhenConfigured(env()); }
    @Test void withRetriesDisabledTheFailureIsFinalAndNothingIsScheduled() { RetryPipelineContract.withRetriesDisabledTheFailureIsFinalAndNothingIsScheduled(env()); }
    @Test void aWorkflowCancelledWhileWaitingIsNotRetried() { RetryPipelineContract.aWorkflowCancelledWhileWaitingIsNotRetried(env()); }
    @Test void retriesScheduledBeforeARestartAreStartedByTheNewProcess() { RetryPipelineContract.retriesScheduledBeforeARestartAreStartedByTheNewProcess(env()); }
    @Test void aRetryClaimedByAProcessThatDiedIsTakenOverAndRunOnce() { RetryPipelineContract.aRetryClaimedByAProcessThatDiedIsTakenOverAndRunOnce(env()); }
    @Test void twoInstancesNeverStartTheSameRetry() { RetryPipelineContract.twoInstancesNeverStartTheSameRetry(env()); }
    @Test void aWorkerThatLostItsLeaseSchedulesNoRetry() { RetryPipelineContract.aWorkerThatLostItsLeaseSchedulesNoRetry(env()); }
    @Test void aRetryOfALeasedRunWaitsUntilTheLeaseHolderIsDone() { RetryPipelineContract.aRetryOfALeasedRunWaitsUntilTheLeaseHolderIsDone(env()); }
}
