package com.repoimpact.store;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Reads the {@code workflow_event} table. The stores write to it with {@link #insert} on their own connection. */
public class JdbcWorkflowHistory implements WorkflowHistory {

    private static final String COLUMNS = "id, kind, run_id, analysis_id, from_status, to_status, reason, created_at";

    private final DataSource dataSource;

    public JdbcWorkflowHistory(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /** Appends one event on the caller's connection, so it commits or rolls back together with the status change. */
    static void insert(Connection c, Instant at, WorkflowKind kind, long runId, long analysisId, String from, String to,
                       String reason) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO workflow_event (kind, run_id, analysis_id, "
                + "from_status, to_status, reason, created_at) VALUES (?,?,?,?,?,?,?)")) {
            ps.setString(1, kind.name());
            ps.setLong(2, runId);
            ps.setLong(3, analysisId);
            ps.setString(4, from);
            ps.setString(5, to);
            ps.setString(6, InMemoryWorkflowHistory.clean(reason));
            ps.setTimestamp(7, Timestamp.from(at));
            ps.executeUpdate();
        }
    }

    @Override
    public List<WorkflowEvent> forAnalysis(long analysisId) {
        return query("SELECT " + COLUMNS + " FROM workflow_event WHERE analysis_id = ? ORDER BY id", analysisId);
    }

    @Override
    public List<WorkflowEvent> forRun(WorkflowKind kind, long runId) {
        return query("SELECT " + COLUMNS + " FROM workflow_event WHERE kind = ? AND run_id = ? ORDER BY id",
                kind.name(), runId);
    }

    private List<WorkflowEvent> query(String sql, Object... params) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            List<WorkflowEvent> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new WorkflowEvent(rs.getLong(1), WorkflowKind.valueOf(rs.getString(2)), rs.getLong(3),
                            rs.getLong(4), rs.getString(5), rs.getString(6), rs.getString(7),
                            rs.getTimestamp(8).toInstant()));
                }
            }
            return out;
        } catch (SQLException e) {
            throw new StoreException("Could not read the workflow history", e);
        }
    }
}
