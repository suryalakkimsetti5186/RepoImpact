package com.repoimpact.store;

import com.repoimpact.it.ItEnvironment;
import com.repoimpact.it.MySqlSupport;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.TimeZone;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * MySQL date semantics the lease SQL depends on: CURRENT_TIMESTAMP(6), TIMESTAMPADD and the way Connector/J turns
 * DATETIME(6) back into an Instant when the server or the JVM is not on UTC. Needs a real MySQL.
 */
class MySqlTimeSemanticsIT {

    private static String scalar(DataSource ds, String sql) throws SQLException {
        try (Connection c = ds.getConnection(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        }
    }

    @Test
    void timestampAddOfSecondsToCurrentTimestampIsExactToTheMicrosecond() throws Exception {
        DataSource ds = MySqlSupport.newDatabase().dataSource();
        // CURRENT_TIMESTAMP(6) is constant inside one statement, so the difference is exactly the added seconds.
        assertEquals("5000000", scalar(ds,
                "SELECT TIMESTAMPDIFF(MICROSECOND, CURRENT_TIMESTAMP(6), TIMESTAMPADD(SECOND, 5, CURRENT_TIMESTAMP(6)))"));
    }

    @Test
    void leaseColumnsKeepFractionalSeconds() {
        DataSource ds = MySqlSupport.newDatabase().dataSource();
        JdbcLeaseStore leases = new JdbcLeaseStore(ds);
        boolean fractional = false;
        for (int i = 0; i < 20 && !fractional; i++) {
            leases.acquire("ANALYSIS:" + (i + 1), "node/" + i, Duration.ofSeconds(60));
            fractional = MySqlSupport.queryLong(ds,
                    "SELECT COUNT(*) FROM run_lease WHERE MICROSECOND(expires_at) <> 0") > 0;
        }
        assertTrue(fractional, "DATETIME(6) must keep the microseconds that CURRENT_TIMESTAMP(6) produced");
    }

    @Test
    void theStoredExpiryIsNowPlusTtlWhateverTheJvmTimeZoneIs() {
        DataSource ds = MySqlSupport.newDatabase().dataSource();
        TimeZone before = TimeZone.getDefault();
        try {
            for (String zone : new String[]{"UTC", "Pacific/Kiritimati", "America/Los_Angeles", "Asia/Kolkata"}) {
                TimeZone.setDefault(TimeZone.getTimeZone(zone));
                JdbcLeaseStore leases = new JdbcLeaseStore(ds);
                String key = "ANALYSIS:" + Math.abs(zone.hashCode());
                Optional<Lease> lease = leases.acquire(key, "node/" + zone, Duration.ofSeconds(120));
                assertTrue(lease.isPresent(), zone);
                long seconds = Duration.between(Instant.now(), lease.get().expiresAt()).toSeconds();
                assertTrue(seconds > 110 && seconds <= 121, zone + ": expiry was " + seconds + " s ahead");
                assertTrue(leases.isHeld(lease.get()), zone);
                assertFalse(leases.find(key).orElseThrow().expired(), zone);
            }
        } finally {
            TimeZone.setDefault(before);
        }
    }

    @Test
    void theStoredExpiryIsStillCorrectWhenTheServerRunsOnAnotherTimeZone() throws Exception {
        MySqlSupport.Database db = MySqlSupport.newDatabase();
        DataSource ds = db.dataSource();
        String previous = scalar(ds, "SELECT @@GLOBAL.time_zone");
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            st.execute("SET GLOBAL time_zone = '+05:30'");
        } catch (SQLException e) {
            ItEnvironment.require(false, "the MySQL user may not SET GLOBAL time_zone: " + e.getMessage());
            return;
        }
        try {
            // a new data source so the pool opens new sessions that pick up the changed global zone
            DataSource fresh = db.dataSource();
            JdbcLeaseStore leases = new JdbcLeaseStore(fresh);
            Lease lease = leases.acquire("ANALYSIS:7", "node/tz", Duration.ofSeconds(120)).orElseThrow();
            long seconds = Duration.between(Instant.now(), lease.expiresAt()).toSeconds();
            assertTrue(seconds > 110 && seconds <= 121, "expiry was " + seconds + " s ahead with a +05:30 server");
            assertTrue(leases.isHeld(lease));
            assertFalse(leases.find("ANALYSIS:7").orElseThrow().expired());
        } finally {
            try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
                st.execute("SET GLOBAL time_zone = '" + previous.replace("'", "") + "'");
            }
        }
    }

    @Test
    void aLeaseExpiresInRealTime() throws Exception {
        DataSource ds = MySqlSupport.newDatabase().dataSource();
        JdbcLeaseStore leases = new JdbcLeaseStore(ds);
        Lease lease = leases.acquire("ANALYSIS:9", "node/a", Duration.ofSeconds(1)).orElseThrow();
        assertTrue(leases.isHeld(lease));
        Thread.sleep(2300);
        assertFalse(leases.isHeld(lease));
        assertFalse(leases.renew(lease, Duration.ofSeconds(60)), "a lapsed lease is never revived");
        assertTrue(leases.acquire("ANALYSIS:9", "node/b", Duration.ofSeconds(60)).isPresent());
    }
}
