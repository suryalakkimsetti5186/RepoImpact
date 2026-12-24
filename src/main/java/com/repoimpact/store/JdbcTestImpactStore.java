package com.repoimpact.store;

import com.repoimpact.model.Confidence;
import com.repoimpact.tia.DiscoveredTest;
import com.repoimpact.tia.ImpactType;
import com.repoimpact.tia.MappingStrategy;
import com.repoimpact.tia.Recommendation;
import com.repoimpact.tia.TestConfidence;
import com.repoimpact.tia.TestDependency;
import com.repoimpact.tia.TestFramework;
import com.repoimpact.tia.TestImpact;
import com.repoimpact.tia.TestImpactReport;
import com.repoimpact.tia.TestImpactSummary;
import com.repoimpact.tia.TestKind;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Stores test impact results in MySQL (or any database that accepts {@code schema.sql}). All rows of an
 * analysis are replaced in one transaction, so a recomputation never leaves a mixture of old and new
 * results and a repeated request cannot duplicate rows.
 */
public class JdbcTestImpactStore implements TestImpactStore {

    private static final String RUN_COLUMNS = "analysis_id, status, error_message, head_sha, total_tests, disabled_tests, "
            + "changed_methods, affected_production_methods, selected_tests, optional_tests, unmapped_tests, "
            + "not_affected_tests, reduction_selective, reduction_conservative, analysis_millis, confidence_counts, "
            + "impact_type_counts, warnings, started_at, finished_at";

    private final DataSource dataSource;
    private final Clock clock;

    public JdbcTestImpactStore(DataSource dataSource) {
        this(dataSource, Clock.systemUTC());
    }

    public JdbcTestImpactStore(DataSource dataSource, Clock clock) {
        this.dataSource = dataSource;
        this.clock = clock;
    }

    @Override
    public Optional<TiaRun> findRun(long analysisId) {
        try (Connection c = dataSource.getConnection()) {
            return findRun(c, analysisId);
        } catch (SQLException e) {
            throw new StoreException("Could not read test impact state of analysis " + analysisId, e);
        }
    }

    @Override
    public void markRunning(long analysisId, String headSha) {
        try (Connection c = dataSource.getConnection()) {
            int updated = execute(c, "UPDATE test_impact_run SET status = ?, error_message = NULL, head_sha = ?, "
                            + "started_at = ?, finished_at = NULL WHERE analysis_id = ?",
                    TiaStatus.RUNNING.name(), headSha, Timestamp.from(clock.instant()), analysisId);
            if (updated == 0) {
                try {
                    execute(c, "INSERT INTO test_impact_run (analysis_id, status, head_sha, started_at) VALUES (?, ?, ?, ?)",
                            analysisId, TiaStatus.RUNNING.name(), headSha, Timestamp.from(clock.instant()));
                } catch (SQLException e) {
                    if (!isConstraintViolation(e)) {
                        throw e;
                    }
                    // a concurrent request created the row first
                    execute(c, "UPDATE test_impact_run SET status = ?, error_message = NULL, head_sha = ?, started_at = ?, "
                                    + "finished_at = NULL WHERE analysis_id = ?",
                            TiaStatus.RUNNING.name(), headSha, Timestamp.from(clock.instant()), analysisId);
                }
            }
        } catch (SQLException e) {
            throw new StoreException("Could not start test impact analysis " + analysisId, e);
        }
    }

    @Override
    public void complete(long analysisId, String headSha, TestImpactReport report) {
        try (Connection c = dataSource.getConnection()) {
            boolean autoCommit = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                ensureRow(c, analysisId, headSha);
                execute(c, "DELETE FROM test_impact_results WHERE analysis_id = ?", analysisId);
                execute(c, "DELETE FROM test_method_dependencies WHERE test_method_id IN "
                        + "(SELECT id FROM test_methods WHERE analysis_id = ?)", analysisId);
                execute(c, "DELETE FROM test_methods WHERE analysis_id = ?", analysisId);
                insertTests(c, analysisId, report.tests());
                Map<String, Long> ids = testIds(c, analysisId);
                insertDependencies(c, ids, report.dependencies());
                insertResults(c, analysisId, ids, report.impacts());
                TestImpactSummary s = report.summary();
                execute(c, "UPDATE test_impact_run SET status = ?, error_message = NULL, head_sha = ?, "
                                + "total_tests = ?, disabled_tests = ?, changed_methods = ?, affected_production_methods = ?, "
                                + "selected_tests = ?, optional_tests = ?, unmapped_tests = ?, not_affected_tests = ?, "
                                + "reduction_selective = ?, reduction_conservative = ?, analysis_millis = ?, "
                                + "confidence_counts = ?, impact_type_counts = ?, warnings = ?, finished_at = ? "
                                + "WHERE analysis_id = ?",
                        TiaStatus.COMPLETED.name(), headSha, s.totalTests(), s.disabledTests(), s.changedMethods(),
                        s.affectedProductionMethods(), s.selected(), s.optional(), s.unmapped(), s.notAffected(),
                        s.reductionSelective(), s.reductionConservative(), s.analysisMillis(),
                        encode(s.byConfidence()), encode(s.byImpactType()), String.join("\n", report.warnings()),
                        Timestamp.from(clock.instant()), analysisId);
                c.commit();
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(autoCommit);
            }
        } catch (SQLException e) {
            throw new StoreException("Could not store test impact results of analysis " + analysisId, e);
        }
    }

    /** Makes sure the run row exists (a recomputation may complete without anyone having called markRunning). */
    private void ensureRow(Connection c, long analysisId, String headSha) throws SQLException {
        if (findRun(c, analysisId).isPresent()) {
            return;
        }
        try {
            execute(c, "INSERT INTO test_impact_run (analysis_id, status, head_sha, started_at) VALUES (?, ?, ?, ?)",
                    analysisId, TiaStatus.RUNNING.name(), headSha, Timestamp.from(clock.instant()));
        } catch (SQLException e) {
            if (!isConstraintViolation(e)) {
                throw e;
            }
        }
    }

    @Override
    public void fail(long analysisId, String headSha, String message) {
        String text = message == null ? "unknown error" : message.length() > 4000 ? message.substring(0, 4000) : message;
        try (Connection c = dataSource.getConnection()) {
            int updated = execute(c, "UPDATE test_impact_run SET status = ?, error_message = ?, finished_at = ? WHERE analysis_id = ?",
                    TiaStatus.FAILED.name(), text, Timestamp.from(clock.instant()), analysisId);
            if (updated == 0) {
                execute(c, "INSERT INTO test_impact_run (analysis_id, status, error_message, head_sha, started_at, finished_at) "
                                + "VALUES (?, ?, ?, ?, ?, ?)", analysisId, TiaStatus.FAILED.name(), text, headSha,
                        Timestamp.from(clock.instant()), Timestamp.from(clock.instant()));
            }
        } catch (SQLException e) {
            throw new StoreException("Could not record failure of test impact analysis " + analysisId, e);
        }
    }

    @Override
    public Optional<TestImpactReport> report(long analysisId) {
        try (Connection c = dataSource.getConnection()) {
            Optional<TiaRun> run = findRun(c, analysisId);
            if (run.isEmpty() || run.get().summary() == null) {
                return Optional.empty();
            }
            List<DiscoveredTest> tests = new ArrayList<>();
            Map<Long, String> testIdById = new HashMap<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT id, test_id, class_name, method_name, declaring_class, "
                    + "inherited_from, node_id, file_path, package_name, framework, kind, annotations, disabled "
                    + "FROM test_methods WHERE analysis_id = ? ORDER BY id")) {
                ps.setLong(1, analysisId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String annotations = rs.getString(12);
                        tests.add(new DiscoveredTest(rs.getString(2), rs.getString(3), rs.getString(5), rs.getString(6),
                                rs.getString(4), rs.getString(7), rs.getString(8), rs.getString(9),
                                TestFramework.valueOf(rs.getString(10)), TestKind.valueOf(rs.getString(11)),
                                annotations.isEmpty() ? List.of() : Arrays.asList(annotations.split(",")), rs.getBoolean(13)));
                        testIdById.put(rs.getLong(1), rs.getString(2));
                    }
                }
            }
            List<TestDependency> deps = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT d.test_method_id, d.production_method_id, d.confidence, "
                    + "d.strategy, d.call_path FROM test_method_dependencies d JOIN test_methods t ON t.id = d.test_method_id "
                    + "WHERE t.analysis_id = ? ORDER BY d.id")) {
                ps.setLong(1, analysisId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        deps.add(new TestDependency(testIdById.get(rs.getLong(1)), rs.getString(2),
                                Confidence.valueOf(rs.getString(3)), MappingStrategy.valueOf(rs.getString(4)),
                                Arrays.asList(rs.getString(5).split("\n"))));
                    }
                }
            }
            List<TestImpact> impacts = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT test_method_id, impact_type, confidence, reason, "
                    + "recommendation, distance, call_path FROM test_impact_results WHERE analysis_id = ? ORDER BY id")) {
                ps.setLong(1, analysisId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        impacts.add(new TestImpact(testIdById.get(rs.getLong(1)), ImpactType.valueOf(rs.getString(2)),
                                TestConfidence.valueOf(rs.getString(3)), rs.getString(4),
                                Recommendation.valueOf(rs.getString(5)), rs.getInt(6),
                                Arrays.asList(rs.getString(7).split("\n"))));
                    }
                }
            }
            String warnings = readWarnings(c, analysisId);
            return Optional.of(new TestImpactReport(tests, deps, impacts, run.get().summary(),
                    warnings.isEmpty() ? List.of() : Arrays.asList(warnings.split("\n"))));
        } catch (SQLException e) {
            throw new StoreException("Could not read test impact results of analysis " + analysisId, e);
        }
    }

    // ------------------------------------------------------------------ rows

    @Override
<<<<<<< HEAD
    public List<TiaRun> running(int limit) {
        List<Long> ids = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT analysis_id FROM test_impact_run WHERE status = ? "
                     + "ORDER BY analysis_id ASC LIMIT ?")) {
            ps.setString(1, TiaStatus.RUNNING.name());
            ps.setInt(2, Math.max(limit, 0));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getLong(1));
                }
            }
        } catch (SQLException e) {
            throw new StoreException("Could not list running test impact runs", e);
        }
        List<TiaRun> out = new ArrayList<>();
        for (long id : ids) {
            findRun(id).filter(r -> r.status() == TiaStatus.RUNNING).ifPresent(out::add);
        }
        return out;
    }

    @Override
    public boolean interrupt(long analysisId, String message) {
        try (Connection c = dataSource.getConnection()) {
            return execute(c, "UPDATE test_impact_run SET status = ?, error_message = ?, finished_at = ? "
                            + "WHERE analysis_id = ? AND status = ?", TiaStatus.INTERRUPTED.name(), message,
                    Timestamp.from(clock.instant()), analysisId, TiaStatus.RUNNING.name()) > 0;
        } catch (SQLException e) {
            throw new StoreException("Could not interrupt test impact run " + analysisId, e);
        }
    }

    @Override
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
    public List<Long> interruptRunningBefore(Instant cutoff, String message) {
        try (Connection c = dataSource.getConnection()) {
            List<Long> ids = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT analysis_id FROM test_impact_run WHERE status = ? "
                    + "AND (started_at IS NULL OR started_at < ?) ORDER BY analysis_id ASC")) {
                ps.setString(1, TiaStatus.RUNNING.name());
                ps.setTimestamp(2, Timestamp.from(cutoff));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        ids.add(rs.getLong(1));
                    }
                }
            }
            List<Long> changed = new ArrayList<>();
            for (long id : ids) {
                if (execute(c, "UPDATE test_impact_run SET status = ?, error_message = ?, finished_at = ? "
                                + "WHERE analysis_id = ? AND status = ?", TiaStatus.INTERRUPTED.name(), message,
                        Timestamp.from(clock.instant()), id, TiaStatus.RUNNING.name()) > 0) {
                    changed.add(id);
                }
            }
            return changed;
        } catch (SQLException e) {
            throw new StoreException("Could not interrupt stale test impact runs", e);
        }
    }

    private static void insertTests(Connection c, long analysisId, List<DiscoveredTest> tests) throws SQLException {
        if (tests.isEmpty()) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO test_methods (analysis_id, test_id, class_name, method_name, "
                + "declaring_class, inherited_from, node_id, file_path, package_name, framework, kind, annotations, disabled) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            for (DiscoveredTest t : tests) {
                ps.setLong(1, analysisId);
                ps.setString(2, t.testId());
                ps.setString(3, t.className());
                ps.setString(4, t.methodName());
                ps.setString(5, t.declaringClass());
                ps.setString(6, t.inheritedFrom());
                ps.setString(7, t.nodeId());
                ps.setString(8, t.file());
                ps.setString(9, t.packageName());
                ps.setString(10, t.framework().name());
                ps.setString(11, t.kind().name());
                ps.setString(12, String.join(",", t.annotations()));
                ps.setBoolean(13, t.disabled());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static Map<String, Long> testIds(Connection c, long analysisId) throws SQLException {
        Map<String, Long> ids = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, test_id FROM test_methods WHERE analysis_id = ?")) {
            ps.setLong(1, analysisId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.put(rs.getString(2), rs.getLong(1));
                }
            }
        }
        return ids;
    }

    private static void insertDependencies(Connection c, Map<String, Long> ids, List<TestDependency> deps) throws SQLException {
        if (deps.isEmpty()) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO test_method_dependencies (test_method_id, "
                + "production_method_id, confidence, strategy, call_path) VALUES (?, ?, ?, ?, ?)")) {
            for (TestDependency d : deps) {
                ps.setLong(1, ids.get(d.testId()));
                ps.setString(2, d.productionMethodId());
                ps.setString(3, d.confidence().name());
                ps.setString(4, d.strategy().name());
                ps.setString(5, String.join("\n", d.callPath()));
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static void insertResults(Connection c, long analysisId, Map<String, Long> ids, List<TestImpact> impacts) throws SQLException {
        if (impacts.isEmpty()) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO test_impact_results (analysis_id, test_method_id, "
                + "impact_type, confidence, reason, recommendation, distance, call_path) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
            for (TestImpact i : impacts) {
                ps.setLong(1, analysisId);
                ps.setLong(2, ids.get(i.testId()));
                ps.setString(3, i.impactType().name());
                ps.setString(4, i.confidence().name());
                ps.setString(5, i.reason());
                ps.setString(6, i.recommendation().name());
                ps.setInt(7, i.distance());
                ps.setString(8, String.join("\n", i.path()));
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private Optional<TiaRun> findRun(Connection c, long analysisId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT " + RUN_COLUMNS + " FROM test_impact_run WHERE analysis_id = ?")) {
            ps.setLong(1, analysisId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                TiaStatus status = TiaStatus.valueOf(rs.getString(2));
                boolean hasResults = rs.getString(16) != null;
                TestImpactSummary summary = hasResults ? new TestImpactSummary(rs.getInt(5), rs.getInt(6), rs.getInt(7),
                        rs.getInt(8), rs.getInt(9), rs.getInt(10), rs.getInt(11), rs.getInt(12), decode(rs.getString(16)),
                        decode(rs.getString(17)), rs.getDouble(13), rs.getDouble(14), rs.getLong(15)) : null;
                return Optional.of(new TiaRun(rs.getLong(1), status, rs.getString(3), rs.getString(4), summary,
                        instant(rs, 19), instant(rs, 20)));
            }
        }
    }

    private static String readWarnings(Connection c, long analysisId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT warnings FROM test_impact_run WHERE analysis_id = ?")) {
            ps.setLong(1, analysisId);
            try (ResultSet rs = ps.executeQuery()) {
                String w = rs.next() ? rs.getString(1) : null;
                return w == null ? "" : w;
            }
        }
    }

    private static String encode(Map<String, Integer> counts) {
        StringBuilder sb = new StringBuilder();
        counts.forEach((k, v) -> sb.append(sb.length() == 0 ? "" : ",").append(k).append('=').append(v));
        return sb.toString();
    }

    private static Map<String, Integer> decode(String text) {
        Map<String, Integer> out = new LinkedHashMap<>();
        if (text != null && !text.isEmpty()) {
            for (String part : text.split(",")) {
                int eq = part.indexOf('=');
                out.put(part.substring(0, eq), Integer.parseInt(part.substring(eq + 1)));
            }
        }
        return out;
    }

    private static Instant instant(ResultSet rs, int column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }

    private static int execute(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            return ps.executeUpdate();
        }
    }

    private static boolean isConstraintViolation(SQLException e) {
        for (SQLException x = e; x != null; x = x.getNextException()) {
            if (x.getSQLState() != null && x.getSQLState().startsWith("23")) {
                return true;
            }
        }
        return false;
    }
<<<<<<< HEAD

    @Override
    public java.util.Map<String, Long> countByStatus() {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT status, COUNT(*) FROM test_impact_run GROUP BY status");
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
