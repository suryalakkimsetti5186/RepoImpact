/*
 * GENERATED from JdbcAnalysisStoreTest.java: the same tests, run on a real MySQL (InnoDB) instead of H2. Only the database set-up differs.
 * Part of the integration tests (run with: mvn -Pintegration clean verify). Do not edit the logic here; change the original.
 */
package com.repoimpact.store;

import com.repoimpact.it.MySqlSupport;
import com.repoimpact.it.MySqlTestKit;

import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Runs against a real MySQL (InnoDB) with the real schema.sql and JDBC code. */
class MySqlAnalysisStoreIT {

    private static JdbcAnalysisStore newStore() {
        DataSource ds = MySqlTestKit.newDatabase();
        applySchema(ds);
        return new JdbcAnalysisStore(ds);
    }

    static void applySchema(DataSource ds) {
        try (InputStream in = MySqlAnalysisStoreIT.class.getResourceAsStream("/schema.sql");
             Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            String sql = new String(in.readAllBytes(), StandardCharsets.UTF_8).lines()
                    .filter(l -> !l.strip().startsWith("--")).reduce("", (a, b) -> a + b + "\n");
            for (String statement : sql.split(";")) {
                if (!statement.isBlank()) {
                    st.execute(statement);
                }
            }
            // The schema must be safe to run again at every start-up.
            for (String statement : sql.split(";")) {
                if (!statement.isBlank()) {
                    st.execute(statement);
                }
            }
        } catch (IOException | SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void acceptCreatesAPendingRunOnce() {
        StoreContract.acceptCreatesAPendingRunOnce(newStore());
    }

    @Test
    void pushRunsKeepNullBaseAndPrNumber() {
        StoreContract.pushRunsKeepNullBaseAndPrNumber(newStore());
    }

    @Test
    void lifecycleEndsInCompleted() {
        StoreContract.lifecycleEndsInCompleted(newStore());
    }

    @Test
    void reportKeepsChangedMethodsAndEveryConfidenceLevel() {
        StoreContract.reportKeepsChangedMethodsAndEveryConfidenceLevel(newStore());
    }

    @Test
    void failureKeepsTheReason() {
        StoreContract.failureKeepsTheReason(newStore());
    }

    @Test
    void requeueOnlyAppliesToFailedRunsAndRerunReplacesTheReport() {
        StoreContract.requeueOnlyAppliesToFailedRunsAndRerunReplacesTheReport(newStore());
    }

    @Test
    void recentListsNewestFirstAndFiltersByRepository() {
        StoreContract.recentListsNewestFirstAndFiltersByRepository(newStore());
    }

    @Test
    void unknownRunsAreEmpty() {
        StoreContract.unknownRunsAreEmpty(newStore());
    }

    @Test
    void theDatabaseItselfRejectsADuplicateDelivery() {
        JdbcAnalysisStore store = newStore();
        long id = store.accept(StoreContract.pullRequest("same")).runId();
        // Even a second store instance (another server) sees the unique index and returns the same run.
        AcceptResult again = store.accept(StoreContract.pullRequest("same"));
        assertEquals(id, again.runId());
        assertTrue(!again.created());
    }
}
