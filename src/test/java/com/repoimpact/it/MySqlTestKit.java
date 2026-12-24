package com.repoimpact.it;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/** Helpers that the MySQL copies of the Jdbc*Test classes use in place of their H2-specific ones. */
public final class MySqlTestKit {

    private MySqlTestKit() {
    }

    /** A new database with schema.sql applied, as a plain data source. */
    public static DataSource newDatabase() {
        return MySqlSupport.newDatabase().dataSource();
    }

    /** Makes a lease look long expired without waiting: its expiry is moved to the year 2000. */
    public static void expireRow(DataSource ds, String key) {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "UPDATE run_lease SET expires_at = TIMESTAMP '2000-01-01 00:00:00' WHERE lease_key = ?")) {
            ps.setString(1, key);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }
}
