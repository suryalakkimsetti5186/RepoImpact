package com.repoimpact.store;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Retry records in the {@code workflow_retry} table. As with leases, every decision about time is made by the database:
 * due times are {@code CURRENT_TIMESTAMP(6)} plus whole seconds, and "is it due" is compared inside the statement that
 * claims the row, so instance clocks never matter. Claiming is one conditional UPDATE per row, so of several instances
 * claiming at once exactly one gets each record. Nothing is held open while a retry waits: waiting is just a stored time.
 *
 * <p>Written for MySQL and run in tests on H2 in MySQL mode; not yet run on MySQL itself.
 */
public class JdbcRetryStore implements RetryStore {

    private static final String NOW = "CURRENT_TIMESTAMP(6)";
    private static final String COLUMNS = "kind, run_id, state, attempt, max_attempts, category, reason, next_retry_at, created_at, updated_at";
    private static final int MAX_REASON = 200;

    private final DataSource dataSource;

    public JdbcRetryStore(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    private static long seconds(long value) {
        if (value < 0 || value > 31_536_000L) {
            throw new IllegalArgumentException("A retry delay is between 0 seconds and one year, not " + value);
        }
        return value;
    }

    private static String cap(String text) {
        return text.length() <= MAX_REASON ? text : text.substring(0, MAX_REASON);
    }

    @Override
    public RetryRecord record(RetryKind kind, long runId, RetryDecision d, Lease lease) {
        String next = d.state() == RetryState.SCHEDULED ? "TIMESTAMPADD(SECOND, " + seconds(d.delaySeconds()) + ", " + NOW + ")" : "NULL";
        try (Connection c = dataSource.getConnection()) {
            boolean autoCommit = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                if (lease != null) {
                    JdbcLeaseStore.requireHeld(c, lease);
                }
                int updated = update(c, kind, runId, d, next);
                if (updated == 0) {
                    try {
                        execute(c, "INSERT INTO workflow_retry (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, " + next + ", " + NOW + ", " + NOW + ")",
                                kind.name(), runId, d.state().name(), d.attempt(), d.maxAttempts(), d.category().name(), cap(d.reason()));
                    } catch (SQLException e) {
                        c.rollback();
                        if (!isDuplicateKey(e)) {
                            throw e;
                        }
                        // a concurrent writer created it first: replace its record in a fresh transaction
                        if (lease != null) {
                            JdbcLeaseStore.requireHeld(c, lease);
                        }
                        update(c, kind, runId, d, next);
                    }
                }
                RetryRecord stored = read(c, kind, runId).orElseThrow(() -> new StoreException("The retry record vanished", null));
                c.commit();
                return stored;
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(autoCommit);
            }
        } catch (SQLException e) {
            throw new StoreException("Could not record the retry state of " + kind + " " + runId, e);
        }
    }

    private static int update(Connection c, RetryKind kind, long runId, RetryDecision d, String next) throws SQLException {
        return execute(c, "UPDATE workflow_retry SET state = ?, attempt = ?, max_attempts = ?, category = ?, reason = ?, next_retry_at = "
                        + next + ", updated_at = " + NOW + " WHERE kind = ? AND run_id = ?",
                d.state().name(), d.attempt(), d.maxAttempts(), d.category().name(), cap(d.reason()), kind.name(), runId);
    }

    @Override
    public Optional<RetryRecord> find(RetryKind kind, long runId) {
        try (Connection c = dataSource.getConnection()) {
            return read(c, kind, runId);
        } catch (SQLException e) {
            throw new StoreException("Could not read the retry state of " + kind + " " + runId, e);
        }
    }

    @Override
    public int attemptsInProgress(RetryKind kind, long runId) {
        return find(kind, runId).filter(r -> r.state() == RetryState.DISPATCHED).map(RetryRecord::attempt).orElse(0);
    }

    @Override
    public List<RetryRecord> claimDue(int limit, long staleDispatchSeconds) {
        long stale = seconds(staleDispatchSeconds);
        String due = "((state = 'SCHEDULED' AND next_retry_at <= " + NOW + ") OR (state = 'DISPATCHED' AND updated_at <= TIMESTAMPADD(SECOND, -"
                + stale + ", " + NOW + ")))";
        try (Connection c = dataSource.getConnection()) {
            List<String[]> candidates = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT kind, run_id FROM workflow_retry WHERE " + due
                    + " ORDER BY COALESCE(next_retry_at, updated_at) ASC, kind ASC, run_id ASC LIMIT ?")) {
                ps.setInt(1, Math.max(1, limit));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        candidates.add(new String[] {rs.getString(1), String.valueOf(rs.getLong(2))});
                    }
                }
            }
            List<RetryRecord> claimed = new ArrayList<>();
            for (String[] key : candidates) {
                // the same condition again, in the statement that changes the row: only one claimant can match it
                int won = execute(c, "UPDATE workflow_retry SET state = 'DISPATCHED', updated_at = " + NOW + " WHERE kind = ? AND run_id = ? AND " + due,
                        key[0], Long.parseLong(key[1]));
                if (won == 1) {
                    read(c, RetryKind.valueOf(key[0]), Long.parseLong(key[1])).ifPresent(claimed::add);
                }
            }
            return claimed;
        } catch (SQLException e) {
            throw new StoreException("Could not claim due retries", e);
        }
    }

    private boolean change(String set, String where, RetryKind kind, long runId, Object... extra) {
        List<Object> params = new ArrayList<>(List.of(extra));
        params.add(kind.name());
        params.add(runId);
        try (Connection c = dataSource.getConnection()) {
            return execute(c, "UPDATE workflow_retry SET " + set + ", updated_at = " + NOW + " WHERE " + where + " AND kind = ? AND run_id = ?",
                    params.toArray()) == 1;
        } catch (SQLException e) {
            throw new StoreException("Could not change the retry state of " + kind + " " + runId, e);
        }
    }

    @Override
    public boolean markSucceeded(RetryKind kind, long runId) {
        return change("state = 'SUCCEEDED', next_retry_at = NULL", "state = 'DISPATCHED'", kind, runId);
    }

    @Override
    public boolean cancel(RetryKind kind, long runId, String code) {
        return change("state = 'CANCELLED', next_retry_at = NULL, reason = ?", "state IN ('SCHEDULED', 'DISPATCHED')", kind, runId,
                cap("CANCELLED: " + code));
    }

    @Override
    public boolean reschedule(RetryKind kind, long runId, long delaySeconds) {
        return change("state = 'SCHEDULED', next_retry_at = TIMESTAMPADD(SECOND, " + seconds(delaySeconds) + ", " + NOW + ")",
                "state = 'DISPATCHED'", kind, runId);
    }

    @Override
    public boolean touch(RetryKind kind, long runId) {
        return change("state = 'DISPATCHED'", "state = 'DISPATCHED'", kind, runId);
    }

    @Override
    public List<RetryRecord> byState(RetryState state, int limit) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT " + COLUMNS + " FROM workflow_retry WHERE state = ? ORDER BY kind ASC, run_id ASC LIMIT ?")) {
            ps.setString(1, state.name());
            ps.setInt(2, Math.max(1, limit));
            List<RetryRecord> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(map(rs));
                }
            }
            return out;
        } catch (SQLException e) {
            throw new StoreException("Could not list retries", e);
        }
    }

    private static Optional<RetryRecord> read(Connection c, RetryKind kind, long runId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT " + COLUMNS + " FROM workflow_retry WHERE kind = ? AND run_id = ?")) {
            ps.setString(1, kind.name());
            ps.setLong(2, runId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(map(rs)) : Optional.empty();
            }
        }
    }

    private static RetryRecord map(ResultSet rs) throws SQLException {
        java.sql.Timestamp next = rs.getTimestamp(8);
        return new RetryRecord(RetryKind.valueOf(rs.getString(1)), rs.getLong(2), RetryState.valueOf(rs.getString(3)), rs.getInt(4),
                rs.getInt(5), FailureCategory.valueOf(rs.getString(6)), rs.getString(7), next == null ? null : next.toInstant(),
                rs.getTimestamp(9).toInstant(), rs.getTimestamp(10).toInstant());
    }

    private static int execute(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            return ps.executeUpdate();
        }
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

    @Override
    public java.util.Map<String, Long> countByKindAndState() {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT kind, state, COUNT(*) FROM workflow_retry GROUP BY kind, state");
             ResultSet rs = ps.executeQuery()) {
            java.util.Map<String, Long> out = new java.util.TreeMap<>();
            while (rs.next()) {
                out.put(rs.getString(1) + "/" + rs.getString(2), rs.getLong(3));
            }
            return out;
        } catch (SQLException e) {
            throw new StoreException("Could not count retries", e);
        }
    }
}
