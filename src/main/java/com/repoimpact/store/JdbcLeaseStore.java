package com.repoimpact.store;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Optional;

/**
 * Leases in the {@code run_lease} table, shared by every application instance that uses the database.
 *
 * <p>Every decision about time is made by the database: expiry is compared with {@code CURRENT_TIMESTAMP(6)} inside the
 * same statement that changes the row, and new expiry times are computed from it, so the clocks (and time zones) of the
 * application instances never enter into it. Acquisition is one conditional UPDATE (take over an expired lease) or one
 * INSERT (nobody holds it); the primary key and row locks make both atomic, so of any number of concurrent callers at most
 * one succeeds. No transaction is held while a worker does its long work: leases are short statements.
 *
 * <p>Written for MySQL and run in tests on H2 in MySQL mode. Only standard functions are used ({@code CURRENT_TIMESTAMP(6)},
 * {@code TIMESTAMPADD(SECOND, n, ts)}). It has not been run on MySQL itself.
 */
public class JdbcLeaseStore implements LeaseStore {

    private static final String NOW = "CURRENT_TIMESTAMP(6)";

    private final DataSource dataSource;

    public JdbcLeaseStore(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /** The expiry expression for a ttl. The seconds are a validated int, never text from outside, so it is safe to inline. */
    private static String expiry(Duration ttl) {
        long seconds = ttl.toSeconds();
        if (seconds < 1 || seconds > 86_400) {
            throw new IllegalArgumentException("A lease lasts between 1 second and 1 day, not " + ttl);
        }
        return "TIMESTAMPADD(SECOND, " + seconds + ", " + NOW + ")";
    }

    @Override
    public Optional<Lease> acquire(String key, String owner, Duration ttl) {
        // Claimants of DIFFERENT keys can deadlock on InnoDB gap locks (UPDATE of a missing key, then INSERT). The loser is
        // rolled back although nobody holds its key, so it must try again instead of reporting "held by someone else".
        for (int attempt = 1; ; attempt++) {
            try {
                return acquireOnce(key, owner, ttl);
            } catch (ContentionException e) {
                if (attempt >= CONTENTION_ATTEMPTS) {
                    throw new StoreException("Could not acquire the lease " + key + ": database contention", e.getCause());
                }
                try {
                    Thread.sleep(10L * attempt + java.util.concurrent.ThreadLocalRandom.current().nextInt(30));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new StoreException("Interrupted while acquiring the lease " + key, ie);
                }
            }
        }
    }

    private static final int CONTENTION_ATTEMPTS = 8;

    private static final class ContentionException extends RuntimeException {
        ContentionException(SQLException cause) {
            super(cause);
        }
    }

    private Optional<Lease> acquireOnce(String key, String owner, Duration ttl) {
        String until = expiry(ttl);
        try (Connection c = dataSource.getConnection()) {
            boolean autoCommit = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                int taken = execute(c, "UPDATE run_lease SET lease_owner = ?, acquired_at = " + NOW + ", heartbeat_at = " + NOW
                        + ", expires_at = " + until + " WHERE lease_key = ? AND expires_at <= " + NOW, owner, key);
                if (taken == 0) {
                    try {
                        execute(c, "INSERT INTO run_lease (lease_key, lease_owner, acquired_at, heartbeat_at, expires_at) "
                                + "VALUES (?, ?, " + NOW + ", " + NOW + ", " + until + ")", key, owner);
                    } catch (SQLException e) {
                        c.rollback();
                        if (isDuplicateKey(e)) {
                            return Optional.empty(); // somebody holds a valid lease, or won the race to create it
                        }
                        throw e;
                    }
                }
                Optional<Lease> stored = read(c, key);
                if (stored.isEmpty() || !stored.get().owner().equals(owner)) {
                    c.rollback();
                    return Optional.empty();
                }
                c.commit();
                return stored;
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(autoCommit);
            }
        } catch (SQLException e) {
            if (isContention(e)) {
                throw new ContentionException(e);
            }
            throw new StoreException("Could not acquire the lease " + key, e);
        }
    }

    @Override
    public boolean renew(Lease lease, Duration ttl) {
        String until = expiry(ttl);
        try (Connection c = dataSource.getConnection()) {
            return execute(c, "UPDATE run_lease SET heartbeat_at = " + NOW + ", expires_at = " + until
                    + " WHERE lease_key = ? AND lease_owner = ? AND expires_at > " + NOW, lease.key(), lease.owner()) == 1;
        } catch (SQLException e) {
            throw new StoreException("Could not renew the lease " + lease.key(), e);
        }
    }

    @Override
    public boolean release(Lease lease) {
        try (Connection c = dataSource.getConnection()) {
            return execute(c, "DELETE FROM run_lease WHERE lease_key = ? AND lease_owner = ?", lease.key(), lease.owner()) == 1;
        } catch (SQLException e) {
            throw new StoreException("Could not release the lease " + lease.key(), e);
        }
    }

    @Override
    public boolean isHeld(Lease lease) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT 1 FROM run_lease WHERE lease_key = ? AND lease_owner = ? "
                     + "AND expires_at > " + NOW)) {
            ps.setString(1, lease.key());
            ps.setString(2, lease.owner());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new StoreException("Could not check the lease " + lease.key(), e);
        }
    }

    @Override
    public Optional<Info> find(String key) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT lease_owner, expires_at, "
                     + "CASE WHEN expires_at <= " + NOW + " THEN 1 ELSE 0 END FROM run_lease WHERE lease_key = ?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(new Info(new Lease(key, rs.getString(1), rs.getTimestamp(2).toInstant()), rs.getInt(3) == 1));
            }
        } catch (SQLException e) {
            throw new StoreException("Could not read the lease " + key, e);
        }
    }

    /**
     * For a store that is about to write on behalf of a worker: inside the store's own transaction, checks that the lease
     * is still valid and owned by the caller, and keeps the row locked until that transaction ends. A takeover of the same
     * lease has to wait for the write to finish, so a write and a takeover can never both succeed for one run.
     *
     * @throws LeaseLostException when the lease is gone, expired or owned by someone else
     */
    static void requireHeld(Connection c, Lease lease) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM run_lease WHERE lease_key = ? AND lease_owner = ? "
                + "AND expires_at > " + NOW + " FOR UPDATE")) {
            ps.setString(1, lease.key());
            ps.setString(2, lease.owner());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new LeaseLostException(lease.key());
                }
            }
        }
    }

    private static Optional<Lease> read(Connection c, String key) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT lease_owner, expires_at FROM run_lease WHERE lease_key = ?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(new Lease(key, rs.getString(1), rs.getTimestamp(2).toInstant())) : Optional.empty();
            }
        }
    }

    private static int execute(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            return ps.executeUpdate();
        }
    }

    /** Deadlock victim (SQLSTATE 40001, MySQL 1213) or lock wait timeout (MySQL 1205, H2 50200). */
    static boolean isContention(SQLException e) {
        for (SQLException x = e; x != null; x = x.getNextException()) {
            String state = x.getSQLState();
            int code = x.getErrorCode();
            if ((state != null && state.startsWith("40")) || code == 1213 || code == 1205 || code == 50200) {
                return true;
            }
        }
        return false;
    }

    private static boolean isDuplicateKey(SQLException e) {
        for (SQLException x = e; x != null; x = x.getNextException()) {
            String state = x.getSQLState();
            if (state != null && state.startsWith("23")) {
                return true;
            }
        }
        return false;
    }
}
