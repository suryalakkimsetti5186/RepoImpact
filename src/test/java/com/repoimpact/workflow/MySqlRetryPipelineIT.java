/*
 * GENERATED from JdbcRetryPipelineTest.java: the same tests, run on a real MySQL (InnoDB) instead of H2. Only the database set-up differs.
 * Part of the integration tests (run with: mvn -Pintegration clean verify). Do not edit the logic here; change the original.
 */
package com.repoimpact.workflow;

import com.repoimpact.it.MySqlSupport;
import com.repoimpact.it.MySqlTestKit;
import javax.sql.DataSource;

import com.repoimpact.store.JdbcAnalysisStore;
import com.repoimpact.store.JdbcLeaseStore;
import com.repoimpact.store.JdbcRetryStore;
import com.repoimpact.workflow.RetryPipelineContract.Env;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;

/** Runs against a real MySQL (InnoDB) with the real schema.sql and JDBC code. */
class MySqlRetryPipelineIT {

    private static void update(DataSource ds, String sql) {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.executeUpdate(sql);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void expireLease(DataSource ds, String key) {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("UPDATE run_lease SET expires_at = TIMESTAMP '2000-01-01 00:00:00' WHERE lease_key = ?")) {
            ps.setString(1, key);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Env env() {
        DataSource ds = MySqlTestKit.newDatabase();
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
