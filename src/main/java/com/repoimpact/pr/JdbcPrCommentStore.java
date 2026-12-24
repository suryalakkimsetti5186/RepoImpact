package com.repoimpact.pr;

import com.repoimpact.store.StoreException;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.Optional;

/** Stores comment state in the table {@code pr_comment_state}; (repository, pr_number) is unique. */
public class JdbcPrCommentStore implements PrCommentStore {

    private static final String COLUMNS = "repository, pr_number, github_comment_id, comment_url, body_hash, last_analysis_id, "
            + "head_sha, status, error_message, attempts, created_at, updated_at";

    private final DataSource dataSource;

    public JdbcPrCommentStore(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public Optional<PrCommentState> find(String repository, int prNumber) {
        try (Connection c = dataSource.getConnection()) {
            return read(c, repository, prNumber);
        } catch (SQLException e) {
            throw new StoreException("Could not read the comment state of " + repository + "#" + prNumber, e);
        }
    }

    @Override
    public boolean save(PrCommentState s) {
        try (Connection c = dataSource.getConnection()) {
            if (update(c, s) == 1) {
                return true;
            }
            if (read(c, s.repository(), s.prNumber()).isPresent()) {
                return false; // a newer analysis is stored
            }
            try {
                insert(c, s);
                return true;
            } catch (SQLException duplicate) {
                // another instance inserted the row between our check and insert: update it, or lose to a newer analysis
                if (read(c, s.repository(), s.prNumber()).isEmpty()) {
                    throw duplicate;
                }
                return update(c, s) == 1;
            }
        } catch (SQLException e) {
            throw new StoreException("Could not store the comment state of " + s.repository() + "#" + s.prNumber(), e);
        }
    }

    private static int update(Connection c, PrCommentState s) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE pr_comment_state SET github_comment_id = ?, comment_url = ?, "
                + "body_hash = ?, last_analysis_id = ?, head_sha = ?, status = ?, error_message = ?, attempts = ?, updated_at = ? "
                + "WHERE repository = ? AND pr_number = ? AND last_analysis_id <= ?")) {
            int i = 1;
            setLong(ps, i++, s.commentId());
            ps.setString(i++, s.commentUrl());
            ps.setString(i++, s.bodyHash());
            ps.setLong(i++, s.analysisId());
            ps.setString(i++, s.headSha());
            ps.setString(i++, s.status().name());
            ps.setString(i++, s.error());
            ps.setInt(i++, s.attempts());
            ps.setTimestamp(i++, Timestamp.from(s.updatedAt()));
            ps.setString(i++, s.repository());
            ps.setInt(i++, s.prNumber());
            ps.setLong(i, s.analysisId());
            return ps.executeUpdate();
        }
    }

    private static void insert(Connection c, PrCommentState s) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO pr_comment_state (" + COLUMNS + ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?)")) {
            int i = 1;
            ps.setString(i++, s.repository());
            ps.setInt(i++, s.prNumber());
            setLong(ps, i++, s.commentId());
            ps.setString(i++, s.commentUrl());
            ps.setString(i++, s.bodyHash());
            ps.setLong(i++, s.analysisId());
            ps.setString(i++, s.headSha());
            ps.setString(i++, s.status().name());
            ps.setString(i++, s.error());
            ps.setInt(i++, s.attempts());
            ps.setTimestamp(i++, Timestamp.from(s.createdAt()));
            ps.setTimestamp(i, Timestamp.from(s.updatedAt()));
            ps.executeUpdate();
        }
    }

    private static void setLong(PreparedStatement ps, int index, Long value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.BIGINT);
        } else {
            ps.setLong(index, value);
        }
    }

    private static Optional<PrCommentState> read(Connection c, String repository, int prNumber) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT " + COLUMNS + " FROM pr_comment_state WHERE repository = ? AND pr_number = ?")) {
            ps.setString(1, repository);
            ps.setInt(2, prNumber);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                long commentId = rs.getLong("github_comment_id");
                Long id = rs.wasNull() ? null : commentId;
                return Optional.of(new PrCommentState(rs.getString("repository"), rs.getInt("pr_number"), id,
                        rs.getString("comment_url"), rs.getString("body_hash"), rs.getLong("last_analysis_id"),
                        rs.getString("head_sha"), PrCommentStatus.valueOf(rs.getString("status")), rs.getString("error_message"),
                        rs.getInt("attempts"), rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant()));
            }
        }
    }
}
