package com.repoimpact.store;

import com.repoimpact.exec.ExecutionStatus;
import com.repoimpact.exec.TestOutcome;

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
import java.util.List;
import java.util.Optional;

/**
 * Stores execution runs in MySQL (or any database that accepts {@code schema.sql}). {@code enqueue} locks the parent
 * analysis row for the length of one transaction, so two requests for the same analysis cannot both create an active run.
 */
public class JdbcTestExecutionStore implements TestExecutionStore {

    private static final String COLUMNS = "id, analysis_id, repository, pr_number, head_sha, status, reason, build_tool, "
            + "include_optional, selected_test_ids, selected_count, executed_count, passed_count, failed_count, "
            + "error_count, skipped_count, not_run_count, queued_at, started_at, finished_at, duration_ms, log_tail, "
            + "error_message";

    private final DataSource dataSource;
    private final Clock clock;

    public JdbcTestExecutionStore(DataSource dataSource) {
        this(dataSource, Clock.systemUTC());
    }

    public JdbcTestExecutionStore(DataSource dataSource, Clock clock) {
        this.dataSource = dataSource;
        this.clock = clock;
    }

    @Override
    public EnqueueResult enqueue(NewExecutionRun r) {
        try (Connection c = dataSource.getConnection()) {
            boolean autoCommit = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                lockAnalysis(c, r.analysisId());
                Optional<TestExecutionRun> active = query(c, "SELECT " + COLUMNS + " FROM test_execution_run "
                        + "WHERE analysis_id = ? AND status IN (?, ?) ORDER BY id DESC LIMIT 1",
                        r.analysisId(), ExecutionStatus.QUEUED.name(), ExecutionStatus.RUNNING.name());
                if (active.isPresent()) {
                    c.commit();
                    return new EnqueueResult(active.get(), false);
                }
                supersedeEarlierRuns(c, r.analysisId());
                Timestamp now = Timestamp.from(clock.instant());
                boolean done = !r.status().isActive();
                int n = r.selectedTestIds().size();
                long id;
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO test_execution_run (analysis_id, repository, "
                        + "pr_number, head_sha, status, reason, include_optional, selected_test_ids, selected_count, "
                        + "not_run_count, queued_at, finished_at, duration_ms) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                        Statement.RETURN_GENERATED_KEYS)) {
                    int i = 1;
                    ps.setLong(i++, r.analysisId());
                    ps.setString(i++, r.repository());
                    if (r.prNumber() == null) {
                        ps.setNull(i++, java.sql.Types.INTEGER);
                    } else {
                        ps.setInt(i++, r.prNumber());
                    }
                    ps.setString(i++, r.headSha());
                    ps.setString(i++, r.status().name());
                    ps.setString(i++, r.reason());
                    ps.setBoolean(i++, r.includeOptional());
                    ps.setString(i++, String.join("\n", r.selectedTestIds()));
                    ps.setInt(i++, n);
                    ps.setInt(i++, done ? n : 0);
                    ps.setTimestamp(i++, now);
                    if (done) {
                        ps.setTimestamp(i++, now);
                    } else {
                        ps.setNull(i++, java.sql.Types.TIMESTAMP);
                    }
                    if (done) {
                        ps.setLong(i, 0L);
                    } else {
                        ps.setNull(i, java.sql.Types.BIGINT);
                    }
                    ps.executeUpdate();
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        keys.next();
                        id = keys.getLong(1);
                    }
                }
                TestExecutionRun created = query(c, "SELECT " + COLUMNS + " FROM test_execution_run WHERE id = ?", id)
                        .orElseThrow(() -> new SQLException("run vanished after insert"));
                JdbcWorkflowHistory.insert(c, clock.instant(), WorkflowKind.EXECUTION, id, r.analysisId(), null,
                        r.status().name(), r.reason());
                c.commit();
                return new EnqueueResult(created, true);
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(autoCommit);
            }
        } catch (SQLException e) {
            throw new StoreException("Could not register a test execution for analysis " + r.analysisId(), e);
        }
    }

    /** Moves every earlier run of the analysis to SUPERSEDED and records one event per run. Runs inside the enqueue transaction. */
    private void supersedeEarlierRuns(Connection c, long analysisId) throws SQLException {
        List<long[]> rows = new ArrayList<>();
        List<String> statuses = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, status FROM test_execution_run WHERE analysis_id = ? AND status <> ? ORDER BY id")) {
            ps.setLong(1, analysisId);
            ps.setString(2, ExecutionStatus.SUPERSEDED.name());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(new long[]{rs.getLong(1)});
                    statuses.add(rs.getString(2));
                }
            }
        }
        for (int i = 0; i < rows.size(); i++) {
            long id = rows.get(i)[0];
            String from = statuses.get(i);
            Transitions.require(WorkflowKind.EXECUTION, id, from, ExecutionStatus.SUPERSEDED.name());
            execute(c, "UPDATE test_execution_run SET status = ? WHERE id = ?", ExecutionStatus.SUPERSEDED.name(), id);
            JdbcWorkflowHistory.insert(c, clock.instant(), WorkflowKind.EXECUTION, id, analysisId, from,
                    ExecutionStatus.SUPERSEDED.name(), "replaced by a newer execution run");
        }
    }

    /** Serialises concurrent enqueues of one analysis. A missing analysis surfaces later as a foreign key error. */
    private static void lockAnalysis(Connection c, long analysisId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM analysis_run WHERE id = ? FOR UPDATE")) {
            ps.setLong(1, analysisId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
            }
        }
    }

    @Override
    public Optional<TestExecutionRun> find(long runId) {
        try (Connection c = dataSource.getConnection()) {
            return query(c, "SELECT " + COLUMNS + " FROM test_execution_run WHERE id = ?", runId);
        } catch (SQLException e) {
            throw new StoreException("Could not read test execution " + runId, e);
        }
    }

    @Override
    public Optional<TestExecutionRun> latest(long analysisId) {
        try (Connection c = dataSource.getConnection()) {
            return query(c, "SELECT " + COLUMNS + " FROM test_execution_run WHERE analysis_id = ? ORDER BY id DESC LIMIT 1",
                    analysisId);
        } catch (SQLException e) {
            throw new StoreException("Could not read test execution of analysis " + analysisId, e);
        }
    }

    @Override
    public boolean markRunning(long runId) {
<<<<<<< HEAD
        return markRunning(runId, null);
    }

    @Override
    public boolean markRunning(long runId, Lease lease) {
        return inTransaction("Could not start test execution " + runId, c -> {
            if (lease != null) {
                JdbcLeaseStore.requireHeld(c, lease); // lock order: lease, then run
            }
=======
        return inTransaction("Could not start test execution " + runId, c -> {
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
            if (!lockedStatusIs(c, runId, ExecutionStatus.QUEUED)) {
                return false;
            }
            long analysisId = analysisIdOf(c, runId);
            execute(c, "UPDATE test_execution_run SET status = ?, started_at = ? WHERE id = ?",
                    ExecutionStatus.RUNNING.name(), Timestamp.from(clock.instant()), runId);
            JdbcWorkflowHistory.insert(c, clock.instant(), WorkflowKind.EXECUTION, runId, analysisId,
                    ExecutionStatus.QUEUED.name(), ExecutionStatus.RUNNING.name(), null);
            return true;
        });
    }

    @Override
    public boolean cancel(long runId, String reason) {
        String message = "CANCELLED: " + (reason == null || reason.isBlank() ? "cancelled by an operator" : reason);
        String stored = message.length() > 1000 ? message.substring(0, 1000) : message;
        return inTransaction("Could not cancel test execution " + runId, c -> {
            if (!lockedStatusIs(c, runId, ExecutionStatus.QUEUED)) {
                return false;
            }
            long analysisId = analysisIdOf(c, runId);
            Transitions.require(WorkflowKind.EXECUTION, runId, ExecutionStatus.QUEUED.name(), ExecutionStatus.CANCELLED.name());
            execute(c, "UPDATE test_execution_run SET status = ?, reason = ?, finished_at = ? WHERE id = ?",
                    ExecutionStatus.CANCELLED.name(), stored, Timestamp.from(clock.instant()), runId);
            JdbcWorkflowHistory.insert(c, clock.instant(), WorkflowKind.EXECUTION, runId, analysisId,
                    ExecutionStatus.QUEUED.name(), ExecutionStatus.CANCELLED.name(), message);
            return true;
        });
    }

    @Override
    public boolean finish(long runId, ExecutionFinish f, List<TestExecutionResult> results) {
<<<<<<< HEAD
        return finish(runId, f, results, null);
    }

    @Override
    public boolean finish(long runId, ExecutionFinish f, List<TestExecutionResult> results, Lease lease) {
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
        try (Connection c = dataSource.getConnection()) {
            boolean autoCommit = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
<<<<<<< HEAD
                if (lease != null) {
                    JdbcLeaseStore.requireHeld(c, lease); // lock order: lease, then run
                }
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
                Optional<ExecutionStatus> current = lockedStatus(c, runId);
                if (current.isEmpty() || !current.get().isActive()) {
                    c.rollback();
                    return false;
                }
                Transitions.require(WorkflowKind.EXECUTION, runId, current.get().name(), f.status().name());
                long analysisId = analysisIdOf(c, runId);
                int updated = execute(c, "UPDATE test_execution_run SET status = ?, reason = ?, build_tool = ?, "
                                + "selected_count = ?, executed_count = ?, passed_count = ?, failed_count = ?, "
                                + "error_count = ?, skipped_count = ?, not_run_count = ?, finished_at = ?, duration_ms = ?, "
                                + "log_tail = ?, error_message = ? WHERE id = ? AND status IN (?, ?)",
                        f.status().name(), f.reason(), f.buildTool(), f.selected(), f.executed(), f.passed(), f.failed(),
                        f.errors(), f.skipped(), f.notRun(), Timestamp.from(clock.instant()), f.durationMillis(),
                        f.log(), f.error(), runId, ExecutionStatus.QUEUED.name(), ExecutionStatus.RUNNING.name());
                if (updated == 0) {
                    c.rollback();
                    return false;
                }
                JdbcWorkflowHistory.insert(c, clock.instant(), WorkflowKind.EXECUTION, runId, analysisId,
                        current.get().name(), f.status().name(), f.reason());
                execute(c, "DELETE FROM test_execution_result WHERE run_id = ?", runId);
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO test_execution_result (run_id, test_id, "
                        + "outcome, duration_ms, failure_type, failure_message, failure_excerpt) VALUES (?,?,?,?,?,?,?)")) {
                    for (TestExecutionResult x : results) {
                        ps.setLong(1, runId);
                        ps.setString(2, x.testId());
                        ps.setString(3, x.outcome().name());
                        ps.setLong(4, x.durationMillis());
                        ps.setString(5, x.failureType());
                        ps.setString(6, x.failureMessage());
                        ps.setString(7, x.failureExcerpt());
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                c.commit();
                return true;
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(autoCommit);
            }
        } catch (SQLException e) {
            throw new StoreException("Could not store results of test execution " + runId, e);
        }
    }

    @Override
    public ResultPage results(long runId, TestOutcome outcome, int page, int size) {
        try (Connection c = dataSource.getConnection()) {
            String where = outcome == null ? "run_id = ?" : "run_id = ? AND outcome = ?";
            long total;
            try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM test_execution_result WHERE " + where)) {
                bind(ps, outcome == null ? new Object[]{runId} : new Object[]{runId, outcome.name()});
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    total = rs.getLong(1);
                }
            }
            List<TestExecutionResult> items = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT test_id, outcome, duration_ms, failure_type, "
                    + "failure_message, failure_excerpt FROM test_execution_result WHERE " + where
                    + " ORDER BY id LIMIT ? OFFSET ?")) {
                Object[] base = outcome == null ? new Object[]{runId} : new Object[]{runId, outcome.name()};
                Object[] params = java.util.Arrays.copyOf(base, base.length + 2);
                params[base.length] = size;
                params[base.length + 1] = (long) page * size;
                bind(ps, params);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        items.add(new TestExecutionResult(rs.getString(1), TestOutcome.valueOf(rs.getString(2)),
                                rs.getLong(3), rs.getString(4), rs.getString(5), rs.getString(6)));
                    }
                }
            }
            return new ResultPage(items, page, size, total);
        } catch (SQLException e) {
            throw new StoreException("Could not read results of test execution " + runId, e);
        }
    }

    @Override
<<<<<<< HEAD
    public List<TestExecutionRun> active(int limit) {
        List<TestExecutionRun> out = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT id FROM test_execution_run WHERE status IN (?, ?) "
                     + "ORDER BY id ASC LIMIT ?")) {
            ps.setString(1, ExecutionStatus.QUEUED.name());
            ps.setString(2, ExecutionStatus.RUNNING.name());
            ps.setInt(3, Math.max(limit, 0));
            List<Long> ids = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getLong(1));
                }
            }
            for (long id : ids) {
                query(c, "SELECT " + COLUMNS + " FROM test_execution_run WHERE id = ?", id).ifPresent(out::add);
            }
            return out;
        } catch (SQLException e) {
            throw new StoreException("Could not list active test executions", e);
        }
    }

    @Override
    public boolean interrupt(long runId, String reason) {
        return inTransaction("Could not interrupt test execution " + runId, c -> {
            Optional<ExecutionStatus> current = lockedStatus(c, runId);
            if (current.isEmpty() || !current.get().isActive()) {
                return false;
            }
            long analysisId = analysisIdOf(c, runId);
            Transitions.require(WorkflowKind.EXECUTION, runId, current.get().name(), ExecutionStatus.INTERRUPTED.name());
            execute(c, "UPDATE test_execution_run SET status = ?, reason = ?, finished_at = ? WHERE id = ?",
                    ExecutionStatus.INTERRUPTED.name(), reason, Timestamp.from(clock.instant()), runId);
            JdbcWorkflowHistory.insert(c, clock.instant(), WorkflowKind.EXECUTION, runId, analysisId,
                    current.get().name(), ExecutionStatus.INTERRUPTED.name(), reason);
            return true;
        });
    }

    @Override
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
    public int interruptActive(String reason) {
        List<Long> ids = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT id FROM test_execution_run WHERE status IN (?, ?) ORDER BY id")) {
            ps.setString(1, ExecutionStatus.QUEUED.name());
            ps.setString(2, ExecutionStatus.RUNNING.name());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getLong(1));
                }
            }
        } catch (SQLException e) {
            throw new StoreException("Could not recover interrupted test executions", e);
        }
        int changed = 0;
        for (long id : ids) {
            boolean moved = inTransaction("Could not interrupt test execution " + id, c -> {
                Optional<ExecutionStatus> current = lockedStatus(c, id);
                if (current.isEmpty() || !current.get().isActive()) {
                    return false; // finished in the meantime: left alone
                }
                long analysisId = analysisIdOf(c, id);
                Transitions.require(WorkflowKind.EXECUTION, id, current.get().name(), ExecutionStatus.INTERRUPTED.name());
                execute(c, "UPDATE test_execution_run SET status = ?, reason = ?, finished_at = ? WHERE id = ?",
                        ExecutionStatus.INTERRUPTED.name(), reason, Timestamp.from(clock.instant()), id);
                JdbcWorkflowHistory.insert(c, clock.instant(), WorkflowKind.EXECUTION, id, analysisId,
                        current.get().name(), ExecutionStatus.INTERRUPTED.name(), reason);
                return true;
            });
            if (moved) {
                changed++;
            }
        }
        return changed;
    }

    // ------------------------------------------------------------------ helpers

    @FunctionalInterface
    private interface Work<T> {
        T run(Connection c) throws SQLException;
    }

    private <T> T inTransaction(String what, Work<T> work) {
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

    /** Reads the status and locks the row until the transaction ends. */
    private static Optional<ExecutionStatus> lockedStatus(Connection c, long runId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT status FROM test_execution_run WHERE id = ? FOR UPDATE")) {
            ps.setLong(1, runId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(ExecutionStatus.valueOf(rs.getString(1))) : Optional.empty();
            }
        }
    }

    private static boolean lockedStatusIs(Connection c, long runId, ExecutionStatus expected) throws SQLException {
        return lockedStatus(c, runId).orElse(null) == expected;
    }

    private static long analysisIdOf(Connection c, long runId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT analysis_id FROM test_execution_run WHERE id = ?")) {
            ps.setLong(1, runId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private static Optional<TestExecutionRun> query(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                String ids = rs.getString(10);
                List<String> selected = ids == null || ids.isEmpty() ? List.of() : List.of(ids.split("\n", -1));
                Object duration = rs.getObject(21);
                return Optional.of(new TestExecutionRun(rs.getLong(1), rs.getLong(2), rs.getString(3),
                        (Integer) rs.getObject(4), rs.getString(5), ExecutionStatus.valueOf(rs.getString(6)),
                        rs.getString(7), rs.getString(8), rs.getBoolean(9), selected, rs.getInt(11), rs.getInt(12),
                        rs.getInt(13), rs.getInt(14), rs.getInt(15), rs.getInt(16), rs.getInt(17), instant(rs, 18),
                        instant(rs, 19), instant(rs, 20), duration == null ? null : ((Number) duration).longValue(),
                        rs.getString(22), rs.getString(23)));
            }
        }
    }

    private static void bind(PreparedStatement ps, Object[] params) throws SQLException {
        for (int i = 0; i < params.length; i++) {
            ps.setObject(i + 1, params[i]);
        }
    }

    private static Instant instant(ResultSet rs, int column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }

    private static int execute(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, params);
            return ps.executeUpdate();
        }
    }
<<<<<<< HEAD

    @Override
    public java.util.Map<String, Long> countByStatus() {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT status, COUNT(*) FROM test_execution_run GROUP BY status");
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
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
}
