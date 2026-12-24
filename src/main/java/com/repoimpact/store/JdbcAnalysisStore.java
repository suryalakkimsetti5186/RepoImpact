package com.repoimpact.store;

import com.repoimpact.git.ChangeType;
import com.repoimpact.git.ChangedMethod;
import com.repoimpact.github.WebhookEvent;
import com.repoimpact.impact.CommitImpact;
import com.repoimpact.impact.ImpactedMethod;
import com.repoimpact.model.Confidence;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * Stores runs and reports in MySQL (or any database that accepts {@code schema.sql}) over plain JDBC.
 * Duplicate deliveries are caught by the unique index on {@code delivery_id}, so two requests that
 * race each other still produce a single run.
 */
public class JdbcAnalysisStore implements AnalysisStore {

    private static final String RUN_COLUMNS = "id, delivery_id, event_kind, repository, branch, pr_number, base_sha, "
            + "compare_base_sha, head_sha, status, error_message, changed_files, changed_methods, affected_methods, "
            + "warnings, created_at, started_at, finished_at";

    private final DataSource dataSource;
    private final Clock clock;

    public JdbcAnalysisStore(DataSource dataSource) {
        this(dataSource, Clock.systemUTC());
    }

    public JdbcAnalysisStore(DataSource dataSource, Clock clock) {
        this.dataSource = dataSource;
        this.clock = clock;
    }

    @Override
    public AcceptResult accept(RunRequest r) {
        return accept(r, false);
    }

    @Override
    public AcceptResult acceptEvent(RunRequest r) {
        return accept(r, true);
    }

    private AcceptResult accept(RunRequest r, boolean byEventKey) {
        String key = byEventKey ? EventKey.of(r) : null;
        try (Connection c = dataSource.getConnection()) {
            Optional<RunRecord> existing = findByDelivery(c, r.deliveryId());
            if (existing.isPresent()) {
                return new AcceptResult(existing.get().id(), false, existing.get().status());
            }
            Optional<RunRecord> sameEvent = byEventKey ? findByEvent(c, key) : Optional.empty();
            if (sameEvent.isPresent()) {
                return new AcceptResult(sameEvent.get().id(), false, sameEvent.get().status(), true);
            }
            boolean autoCommit = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                long id;
                Instant now = clock.instant();
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO analysis_run (delivery_id, event_kind, repository, branch, pr_number, base_sha, "
                                + "head_sha, status, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        Statement.RETURN_GENERATED_KEYS)) {
                    ps.setString(1, r.deliveryId());
                    ps.setString(2, r.kind().name());
                    ps.setString(3, r.repository());
                    ps.setString(4, r.branch());
                    if (r.prNumber() == null) {
                        ps.setNull(5, java.sql.Types.INTEGER);
                    } else {
                        ps.setInt(5, r.prNumber());
                    }
                    ps.setString(6, r.baseSha());
                    ps.setString(7, r.headSha());
                    ps.setString(8, RunStatus.PENDING.name());
                    ps.setTimestamp(9, Timestamp.from(now));
                    ps.executeUpdate();
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        keys.next();
                        id = keys.getLong(1);
                    }
                }
                if (byEventKey) {
                    execute(c, "INSERT INTO analysis_event_key (event_key, run_id, created_at) VALUES (?, ?, ?)",
                            key, id, Timestamp.from(now));
                }
                JdbcWorkflowHistory.insert(c, now, WorkflowKind.ANALYSIS, id, id, null, RunStatus.PENDING.name(), null);
                c.commit();
                return new AcceptResult(id, true, RunStatus.PENDING);
            } catch (SQLException e) {
                c.rollback();
                c.setAutoCommit(true);
                if (!isDuplicateKey(e)) {
                    throw e;
                }
                // Another request registered the same delivery, or the same logical event, between our check and our
                // insert. Its transaction is committed (the unique key made ours wait for it), so it is visible now.
                Optional<RunRecord> byDelivery = findByDelivery(c, r.deliveryId());
                if (byDelivery.isPresent()) {
                    return new AcceptResult(byDelivery.get().id(), false, byDelivery.get().status());
                }
                RunRecord winner = (byEventKey ? findByEvent(c, key) : Optional.<RunRecord>empty()).orElseThrow(() -> e);
                return new AcceptResult(winner.id(), false, winner.status(), true);
            } finally {
                c.setAutoCommit(autoCommit);
            }
        } catch (SQLException e) {
            throw new StoreException("Could not register delivery " + r.deliveryId(), e);
        }
    }

    @Override
    public boolean requeue(long runId) {
        return inTransaction("Could not requeue run " + runId, c -> {
            Optional<RunStatus> current = lockStatus(c, runId);
            if (current.isEmpty() || (current.get() != RunStatus.FAILED && current.get() != RunStatus.INTERRUPTED)) {
                return false;
            }
<<<<<<< HEAD
            move(c, runId, null, RunStatus.PENDING, "requeued", "error_message = NULL, started_at = NULL, finished_at = NULL");
=======
            move(c, runId, RunStatus.PENDING, "requeued", "error_message = NULL, started_at = NULL, finished_at = NULL");
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
            return true;
        });
    }

    @Override
    public boolean cancel(long runId, String reason) {
        String message = "CANCELLED: " + (reason == null || reason.isBlank() ? "cancelled by an operator" : reason);
        String stored = message.length() > 4000 ? message.substring(0, 4000) : message;
        return inTransaction("Could not cancel run " + runId, c -> {
            Optional<RunStatus> current = lockStatus(c, runId);
            if (current.isEmpty() || current.get() != RunStatus.PENDING) {
                return false;
            }
<<<<<<< HEAD
            move(c, runId, null, RunStatus.CANCELLED, message, "error_message = ?, finished_at = ?", stored,
=======
            move(c, runId, RunStatus.CANCELLED, message, "error_message = ?, finished_at = ?", stored,
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
                    Timestamp.from(clock.instant()));
            return true;
        });
    }

    @Override
    public void markRunning(long runId) {
<<<<<<< HEAD
        markRunning(runId, null);
    }

    @Override
    public void markRunning(long runId, Lease lease) {
        inTransaction("Could not start run " + runId, c -> {
            move(c, runId, lease, RunStatus.RUNNING, null, "started_at = ?", Timestamp.from(clock.instant()));
=======
        inTransaction("Could not start run " + runId, c -> {
            move(c, runId, RunStatus.RUNNING, null, "started_at = ?", Timestamp.from(clock.instant()));
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
            return null;
        });
    }

    @Override
    public void recordCompareBase(long runId, String compareBaseSha) {
        update("UPDATE analysis_run SET compare_base_sha = ? WHERE id = ?", compareBaseSha, runId);
    }

    @Override
    public void complete(long runId, CommitImpact impact) {
<<<<<<< HEAD
        complete(runId, impact, null);
    }

    @Override
    public void complete(long runId, CommitImpact impact, Lease lease) {
        inTransaction("Could not store the report of run " + runId, c -> {
            // The status change comes first: a run that may not be completed (cancelled, interrupted) keeps its old report.
            move(c, runId, lease, RunStatus.COMPLETED, null, "error_message = NULL, changed_files = ?, changed_methods = ?, "
=======
        inTransaction("Could not store the report of run " + runId, c -> {
            // The status change comes first: a run that may not be completed (cancelled, interrupted) keeps its old report.
            move(c, runId, RunStatus.COMPLETED, null, "error_message = NULL, changed_files = ?, changed_methods = ?, "
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
                            + "affected_methods = ?, warnings = ?, finished_at = ?",
                    impact.changes().changedFiles().size(), impact.changes().methods().size(), impact.impacted().size(),
                    String.join("\n", impact.changes().warnings()), Timestamp.from(clock.instant()));
            execute(c, "DELETE FROM changed_method WHERE run_id = ?", runId);
            execute(c, "DELETE FROM affected_method WHERE run_id = ?", runId);
            insertChanged(c, runId, impact.changes().methods());
            insertAffected(c, runId, impact.impacted());
            return null;
        });
    }

    @Override
    public void fail(long runId, String message) {
<<<<<<< HEAD
        fail(runId, message, null);
    }

    @Override
    public void fail(long runId, String message, Lease lease) {
        String shortened = message == null ? "unknown error" : message.length() > 4000 ? message.substring(0, 4000) : message;
        inTransaction("Could not record the failure of run " + runId, c -> {
            move(c, runId, lease, RunStatus.FAILED, shortened, "error_message = ?, finished_at = ?", shortened,
=======
        String shortened = message == null ? "unknown error" : message.length() > 4000 ? message.substring(0, 4000) : message;
        inTransaction("Could not record the failure of run " + runId, c -> {
            move(c, runId, RunStatus.FAILED, shortened, "error_message = ?, finished_at = ?", shortened,
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
                    Timestamp.from(clock.instant()));
            return null;
        });
    }

    @Override
    public Optional<RunRecord> find(long runId) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT " + RUN_COLUMNS + " FROM analysis_run WHERE id = ?")) {
            ps.setLong(1, runId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(readRun(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new StoreException("Could not read run " + runId, e);
        }
    }

    @Override
    public Optional<StoredReport> report(long runId) {
        Optional<RunRecord> run = find(runId);
        if (run.isEmpty()) {
            return Optional.empty();
        }
        try (Connection c = dataSource.getConnection()) {
            List<ChangedMethod> changed = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT method_id, class_name, file, change_type, start_line, "
                    + "end_line FROM changed_method WHERE run_id = ? ORDER BY file, start_line, id")) {
                ps.setLong(1, runId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        changed.add(new ChangedMethod(rs.getString(1), rs.getString(2), rs.getString(3),
                                ChangeType.valueOf(rs.getString(4)), rs.getInt(5), rs.getInt(6)));
                    }
                }
            }
            List<ImpactedMethod> affected = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT method_id, class_name, file, relationship, distance, "
                    + "confidence, call_path FROM affected_method WHERE run_id = ? ORDER BY distance, id")) {
                ps.setLong(1, runId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        affected.add(new ImpactedMethod(rs.getString(1), rs.getString(2), rs.getString(3),
                                ImpactedMethod.Relationship.valueOf(rs.getString(4)), rs.getInt(5),
                                Confidence.valueOf(rs.getString(6)), Arrays.asList(rs.getString(7).split("\n"))));
                    }
                }
            }
            return Optional.of(new StoredReport(run.get(), changed, affected));
        } catch (SQLException e) {
            throw new StoreException("Could not read the report of run " + runId, e);
        }
    }

    @Override
    public List<RunRecord> recent(String repository, int limit) {
        String sql = "SELECT " + RUN_COLUMNS + " FROM analysis_run"
                + (repository == null ? "" : " WHERE LOWER(repository) = LOWER(?)") + " ORDER BY id DESC LIMIT ?";
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            int i = 1;
            if (repository != null) {
                ps.setString(i++, repository);
            }
            ps.setInt(i, Math.max(limit, 0));
            List<RunRecord> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readRun(rs));
                }
            }
            return out;
        } catch (SQLException e) {
            throw new StoreException("Could not list runs", e);
        }
    }

    @Override
    public List<RunRecord> pendingBefore(Instant cutoff, int limit) {
        String sql = "SELECT " + RUN_COLUMNS + " FROM analysis_run WHERE status = ? AND created_at < ? ORDER BY id ASC LIMIT ?";
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, RunStatus.PENDING.name());
            ps.setTimestamp(2, Timestamp.from(cutoff));
            ps.setInt(3, Math.max(limit, 0));
            List<RunRecord> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readRun(rs));
                }
            }
            return out;
        } catch (SQLException e) {
            throw new StoreException("Could not list pending runs", e);
        }
    }

    @Override
<<<<<<< HEAD
    public List<RunRecord> running(int limit) {
        String sql = "SELECT " + RUN_COLUMNS + " FROM analysis_run WHERE status = ? ORDER BY id ASC LIMIT ?";
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, RunStatus.RUNNING.name());
            ps.setInt(2, Math.max(limit, 0));
            List<RunRecord> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readRun(rs));
                }
            }
            return out;
        } catch (SQLException e) {
            throw new StoreException("Could not list running runs", e);
        }
    }

    @Override
    public boolean interrupt(long runId, String message) {
        return inTransaction("Could not interrupt run " + runId, c -> {
            if (lockStatus(c, runId).orElse(null) != RunStatus.RUNNING) {
                return false;
            }
            move(c, runId, null, RunStatus.INTERRUPTED, message, "error_message = ?, finished_at = ?", message,
                    Timestamp.from(clock.instant()));
            return true;
        });
    }

    @Override
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
    public List<Long> interruptRunningBefore(Instant cutoff, String message) {
        List<Long> ids = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT id FROM analysis_run WHERE status = ? AND (started_at IS NULL OR started_at < ?) ORDER BY id ASC")) {
            ps.setString(1, RunStatus.RUNNING.name());
            ps.setTimestamp(2, Timestamp.from(cutoff));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getLong(1));
                }
            }
        } catch (SQLException e) {
            throw new StoreException("Could not interrupt stale runs", e);
        }
        List<Long> changed = new ArrayList<>();
        for (long id : ids) {
            boolean moved = inTransaction("Could not interrupt run " + id, c -> {
                // the lock and the status check keep a run that finished in the meantime untouched
                if (lockStatus(c, id).orElse(null) != RunStatus.RUNNING) {
                    return false;
                }
<<<<<<< HEAD
                move(c, id, null, RunStatus.INTERRUPTED, message, "error_message = ?, finished_at = ?", message,
=======
                move(c, id, RunStatus.INTERRUPTED, message, "error_message = ?, finished_at = ?", message,
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
                        Timestamp.from(clock.instant()));
                return true;
            });
            if (moved) {
                changed.add(id);
            }
        }
        return changed;
    }

    private static void insertChanged(Connection c, long runId, List<ChangedMethod> methods) throws SQLException {
        if (methods.isEmpty()) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO changed_method (run_id, method_id, class_name, file, "
                + "change_type, start_line, end_line) VALUES (?, ?, ?, ?, ?, ?, ?)")) {
            for (ChangedMethod m : methods) {
                ps.setLong(1, runId);
                ps.setString(2, m.methodId());
                ps.setString(3, m.className());
                ps.setString(4, m.file());
                ps.setString(5, m.type().name());
                ps.setInt(6, m.startLine());
                ps.setInt(7, m.endLine());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static void insertAffected(Connection c, long runId, List<ImpactedMethod> methods) throws SQLException {
        if (methods.isEmpty()) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO affected_method (run_id, method_id, class_name, file, "
                + "relationship, distance, confidence, call_path) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
            for (ImpactedMethod m : methods) {
                ps.setLong(1, runId);
                ps.setString(2, m.methodId());
                ps.setString(3, m.className());
                ps.setString(4, m.file());
                ps.setString(5, m.relationship().name());
                ps.setInt(6, m.distance());
                ps.setString(7, m.confidence().name());
                ps.setString(8, String.join("\n", m.path()));
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    @FunctionalInterface
    private interface Work<T> {
        T run(Connection c) throws SQLException;
    }

    /** Runs the work in one transaction. A rule violation ({@link IllegalTransitionException}) rolls back and propagates as it is. */
<<<<<<< HEAD
    /** A transaction lost to an InnoDB deadlock (1213) or lock wait timeout (1205) was rolled back whole, so it is safe to run again. */
    private static final int CONTENTION_ATTEMPTS = 5;

    private <T> T inTransaction(String what, Work<T> work) {
        for (int attempt = 1; ; attempt++) {
            try {
                return inTransactionOnce(what, work);
            } catch (StoreException e) {
                if (attempt >= CONTENTION_ATTEMPTS || !(e.getCause() instanceof SQLException sql) || !JdbcLeaseStore.isContention(sql)) {
                    throw e;
                }
                try {
                    Thread.sleep(15L * attempt + java.util.concurrent.ThreadLocalRandom.current().nextInt(40));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }

    private <T> T inTransactionOnce(String what, Work<T> work) {
=======
    private <T> T inTransaction(String what, Work<T> work) {
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
        try (Connection c = dataSource.getConnection()) {
            boolean autoCommit = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                T result = work.run(c);
                c.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(autoCommit);
            }
        } catch (SQLException e) {
            throw new StoreException(what, e);
        }
    }

    /** Reads the status and locks the row until the transaction ends, so two writers cannot both pass the rule check. */
    private static Optional<RunStatus> lockStatus(Connection c, long runId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT status FROM analysis_run WHERE id = ? FOR UPDATE")) {
            ps.setLong(1, runId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(RunStatus.valueOf(rs.getString(1))) : Optional.empty();
            }
        }
    }

    /** Checks the rule, changes the status and appends the history event, all on the caller's transaction. */
<<<<<<< HEAD
    private void move(Connection c, long runId, Lease lease, RunStatus to, String reason, String assignments,
                      Object... params) throws SQLException {
        if (lease != null) {
            JdbcLeaseStore.requireHeld(c, lease); // before the run row is locked, so the lock order is always lease, then run
        }
=======
    private void move(Connection c, long runId, RunStatus to, String reason, String assignments, Object... params)
            throws SQLException {
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
        RunStatus from = lockStatus(c, runId).orElseThrow(() -> new IllegalArgumentException("No run " + runId));
        Transitions.require(WorkflowKind.ANALYSIS, runId, from.name(), to.name());
        Object[] all = new Object[params.length + 2];
        all[0] = to.name();
        System.arraycopy(params, 0, all, 1, params.length);
        all[all.length - 1] = runId;
        execute(c, "UPDATE analysis_run SET status = ?" + (assignments.isEmpty() ? "" : ", " + assignments)
                + " WHERE id = ?", all);
        JdbcWorkflowHistory.insert(c, clock.instant(), WorkflowKind.ANALYSIS, runId, runId, from.name(), to.name(), reason);
    }

    private Optional<RunRecord> findByEvent(Connection c, String key) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT run_id FROM analysis_event_key WHERE event_key = ?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                long runId = rs.getLong(1);
                try (PreparedStatement run = c.prepareStatement("SELECT " + RUN_COLUMNS + " FROM analysis_run WHERE id = ?")) {
                    run.setLong(1, runId);
                    try (ResultSet rr = run.executeQuery()) {
                        return rr.next() ? Optional.of(readRun(rr)) : Optional.empty();
                    }
                }
            }
        }
    }

    private Optional<RunRecord> findByDelivery(Connection c, String deliveryId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT " + RUN_COLUMNS + " FROM analysis_run WHERE delivery_id = ?")) {
            ps.setString(1, deliveryId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(readRun(rs)) : Optional.empty();
            }
        }
    }

    private static RunRecord readRun(ResultSet rs) throws SQLException {
        int pr = rs.getInt(6);
        Integer prNumber = rs.wasNull() ? null : pr;
        String warnings = rs.getString(15);
        return new RunRecord(rs.getLong(1), rs.getString(2), WebhookEvent.Kind.valueOf(rs.getString(3)), rs.getString(4),
                rs.getString(5), prNumber, rs.getString(7), rs.getString(8), rs.getString(9),
                RunStatus.valueOf(rs.getString(10)), rs.getString(11), rs.getInt(12), rs.getInt(13), rs.getInt(14),
                warnings == null ? "" : warnings, instant(rs, 16), instant(rs, 17), instant(rs, 18));
    }

    private static Instant instant(ResultSet rs, int column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }

    private int update(String sql, Object... params) {
        try (Connection c = dataSource.getConnection()) {
            return execute(c, sql, params);
        } catch (SQLException e) {
            throw new StoreException("Database update failed", e);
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

    /** MySQL reports duplicate keys as SQLSTATE 23000 (error 1062); other databases use 23505. */
    private static boolean isDuplicateKey(SQLException e) {
        for (SQLException x = e; x != null; x = x.getNextException()) {
            String state = x.getSQLState();
            if (state != null && state.startsWith("23")) {
                return true;
            }
        }
        return false;
    }
<<<<<<< HEAD

    @Override
    public java.util.Map<String, Long> countByStatus() {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT status, COUNT(*) FROM analysis_run GROUP BY status");
             ResultSet rs = ps.executeQuery()) {
            java.util.Map<String, Long> out = new java.util.TreeMap<>();
            while (rs.next()) {
                out.put(rs.getString(1), rs.getLong(2));
            }
            return out;
        } catch (SQLException e) {
            throw new StoreException("Could not count runs by status", e);
        }
    }

    @Override
    public List<RunRecord> active(int limit) {
        String sql = "SELECT " + RUN_COLUMNS + " FROM analysis_run WHERE status IN (?, ?) ORDER BY id ASC LIMIT ?";
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, RunStatus.PENDING.name());
            ps.setString(2, RunStatus.RUNNING.name());
            ps.setInt(3, Math.max(limit, 0));
            List<RunRecord> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readRun(rs));
                }
            }
            return out;
        } catch (SQLException e) {
            throw new StoreException("Could not list active runs", e);
        }
    }
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
}
