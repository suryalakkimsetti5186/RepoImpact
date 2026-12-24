package com.repoimpact.store;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 7.5c schema compatibility on H2 in MySQL mode (not a MySQL run): a fresh database, a 7.5a database (no run_lease,
 * no workflow_retry) and a 7.5b database (no workflow_retry) are all brought to the current schema by running schema.sql,
 * and nothing that was already stored is lost.
 */
class JdbcRetrySchemaTest {

    private static JdbcDataSource empty() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        return ds;
    }

    private static void exec(JdbcDataSource ds, String sql) {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Set<String> tables(JdbcDataSource ds) {
        Set<String> names = new TreeSet<>();
        try (Connection c = ds.getConnection(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT LOWER(table_name) FROM information_schema.tables WHERE table_schema = SCHEMA()")) {
            while (rs.next()) {
                names.add(rs.getString(1));
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        return names;
    }

    private static Set<String> columns(JdbcDataSource ds, String table) {
        Set<String> names = new TreeSet<>();
        try (Connection c = ds.getConnection(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT LOWER(column_name) FROM information_schema.columns WHERE LOWER(table_name) = '" + table
                     + "' AND table_schema = SCHEMA()")) {
            while (rs.next()) {
                names.add(rs.getString(1));
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        return names;
    }

    private static long count(JdbcDataSource ds, String table) {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM " + table)) {
            rs.next();
            return rs.getLong(1);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String schema() {
        try (InputStream in = JdbcRetrySchemaTest.class.getResourceAsStream("/schema.sql")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void aFreshDatabaseGetsTheRetryTableWithItsColumnsAndKey() {
        JdbcDataSource ds = empty();
        JdbcAnalysisStoreTest.applySchema(ds);
        assertTrue(tables(ds).contains("workflow_retry"));
        assertEquals(Set.of("kind", "run_id", "state", "attempt", "max_attempts", "category", "reason", "next_retry_at", "created_at", "updated_at"),
                columns(ds, "workflow_retry"));
        JdbcRetryStore retries = new JdbcRetryStore(ds);
        retries.record(RetryKind.ANALYSIS, 1, RetryStoreContract.scheduled(1, 30), null);
        retries.record(RetryKind.ANALYSIS, 1, RetryStoreContract.scheduled(2, 30), null);
        assertEquals(1, count(ds, "workflow_retry"), "(kind, run_id) is the primary key");
    }

    @Test
    void aDatabaseFrom75bIsUpgradedAndKeepsItsRunsAndLeases() {
        JdbcDataSource ds = empty();
        JdbcAnalysisStoreTest.applySchema(ds);
        JdbcAnalysisStore analyses = new JdbcAnalysisStore(ds);
        long run = analyses.accept(StoreContract.pullRequest("d1")).runId();
        JdbcLeaseStore leases = new JdbcLeaseStore(ds);
        leases.acquire(LeaseKeys.analysis(run), "node-a", Duration.ofHours(1)).orElseThrow();
        exec(ds, "DROP TABLE workflow_retry"); // what a 7.5b database looks like

        JdbcAnalysisStoreTest.applySchema(ds);

        assertTrue(tables(ds).contains("workflow_retry"));
        assertEquals(RunStatus.PENDING, analyses.find(run).orElseThrow().status(), "the run survived");
        assertTrue(leases.find(LeaseKeys.analysis(run)).isPresent(), "the lease survived");
        new JdbcRetryStore(ds).record(RetryKind.ANALYSIS, run, RetryStoreContract.scheduled(1, 30), null);
        assertEquals(1, count(ds, "workflow_retry"));
    }

    @Test
    void aDatabaseFrom75aIsUpgradedAndKeepsItsRunsAndHistory() {
        JdbcDataSource ds = empty();
        JdbcAnalysisStoreTest.applySchema(ds);
        JdbcAnalysisStore analyses = new JdbcAnalysisStore(ds);
        long run = analyses.accept(StoreContract.pullRequest("d1")).runId();
        analyses.markRunning(run);
        analyses.fail(run, "boom");
        long events = count(ds, "workflow_event");
        assertTrue(events > 0);
        exec(ds, "DROP TABLE workflow_retry");
        exec(ds, "DROP TABLE run_lease"); // what a 7.5a database looks like

        JdbcAnalysisStoreTest.applySchema(ds);

        assertTrue(tables(ds).containsAll(Set.of("run_lease", "workflow_retry")));
        assertEquals(RunStatus.FAILED, analyses.find(run).orElseThrow().status());
        assertEquals(events, count(ds, "workflow_event"), "the history is untouched");
        assertTrue(analyses.requeue(run), "the old failed run can be requeued under the new schema");
    }

    @Test
    void runningTheSchemaAgainChangesNothing() {
        JdbcDataSource ds = empty();
        JdbcAnalysisStoreTest.applySchema(ds);
        new JdbcRetryStore(ds).record(RetryKind.COMMENT, 4, RetryStoreContract.scheduled(1, 30), null);
        Set<String> before = tables(ds);
        JdbcAnalysisStoreTest.applySchema(ds);
        assertEquals(before, tables(ds));
        assertEquals(1, count(ds, "workflow_retry"), "re-running keeps the rows");
    }

    /** The schema may only ever add: no statement may drop, truncate or delete anything. */
    @Test
    void theSchemaFileOnlyCreatesTablesThatDoNotExistYet() {
        String sql = schema().lines().filter(l -> !l.strip().startsWith("--")).reduce("", (a, b) -> a + b + "\n").toUpperCase();
        for (String forbidden : new String[] {"DROP ", "TRUNCATE ", "DELETE ", "ALTER TABLE", "RENAME "}) {
            assertFalse(sql.contains(forbidden), "schema.sql must stay additive: " + forbidden);
        }
        for (String statement : sql.split(";")) {
            if (statement.contains("CREATE TABLE")) {
                assertTrue(statement.contains("IF NOT EXISTS"), statement.strip().lines().findFirst().orElse(""));
            }
        }
    }
}
