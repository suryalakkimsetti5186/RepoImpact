package com.repoimpact.store;

import com.repoimpact.it.MySqlSupport;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** schema.sql on a real MySQL: from empty, applied twice, and on a database that predates the newer tables. */
class MySqlSchemaMigrationIT {

    private static final List<String> NEWER_TABLES = List.of("run_lease", "workflow_retry", "workflow_event", "analysis_event_key");

    @Test
    void theSchemaIsIdempotentAndEveryTableIsInnoDbUtf8mb4() throws Exception {
        MySqlSupport.Database db = MySqlSupport.newEmptyDatabase();
        DataSource ds = db.dataSource();
        MySqlSupport.applySchemaTwice(ds);
        try (Connection c = ds.getConnection(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT table_name, engine, table_collation FROM information_schema.tables "
                     + "WHERE table_schema = DATABASE() AND table_type = 'BASE TABLE'")) {
            int n = 0;
            while (rs.next()) {
                n++;
                assertEquals("InnoDB", rs.getString("engine"), rs.getString("table_name"));
                assertTrue(rs.getString("table_collation").startsWith("utf8mb4"), rs.getString("table_name"));
            }
            assertTrue(n >= 15, "expected the full schema, found " + n + " tables");
        }
    }

    @Test
    void aDatabaseWithoutTheNewerTablesIsUpgradedInPlace() throws Exception {
        MySqlSupport.Database db = MySqlSupport.newEmptyDatabase();
        DataSource ds = db.dataSource();
        // Build the older shape: the full schema minus the tables that were added later.
        MySqlSupport.applySchema(ds);
        for (String t : List.of("analysis_event_key", "workflow_retry", "workflow_event", "run_lease")) {
            MySqlSupport.update(ds, "DROP TABLE " + t);
        }
        MySqlSupport.update(ds, "INSERT INTO analysis_run (delivery_id, event_kind, repository, branch, pr_number, head_sha, status, "
                + "changed_files, changed_methods, affected_methods, created_at) VALUES ('old-1','PULL_REQUEST','acme/shop','main',1,"
                + "'" + "a".repeat(40) + "','COMPLETED',1,2,3,CURRENT_TIMESTAMP(6))");

        MySqlSupport.applySchema(ds);

        List<String> present = new ArrayList<>();
        try (Connection c = ds.getConnection(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE()")) {
            while (rs.next()) {
                present.add(rs.getString(1).toLowerCase());
            }
        }
        assertTrue(present.containsAll(NEWER_TABLES), present.toString());
        assertEquals(1, MySqlSupport.queryLong(ds, "SELECT COUNT(*) FROM analysis_run WHERE delivery_id = 'old-1'"));

        // The old row is usable by the current code, and the new tables work.
        JdbcAnalysisStore analyses = new JdbcAnalysisStore(ds);
        long old = MySqlSupport.queryLong(ds, "SELECT id FROM analysis_run WHERE delivery_id = 'old-1'");
        assertEquals("COMPLETED", analyses.find(old).orElseThrow().status().name());
        long fresh = analyses.acceptEvent(StoreFixtures.pullRequest("after-upgrade")).runId();
        Lease lease = new JdbcLeaseStore(ds).acquire(LeaseKeys.analysis(fresh), "node/1", Duration.ofSeconds(60)).orElseThrow();
        analyses.markRunning(fresh, lease);
        assertEquals("RUNNING", analyses.find(fresh).orElseThrow().status().name());
    }
}
