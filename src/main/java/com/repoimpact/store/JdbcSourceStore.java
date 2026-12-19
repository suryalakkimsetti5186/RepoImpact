package com.repoimpact.store;

import com.repoimpact.github.PullRequestSource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Clock;
import java.util.Optional;

/** Stores sources in {@code analysis_run_source}, primary key = delivery id. */
public class JdbcSourceStore implements SourceStore {

    private final DataSource dataSource;
    private final Clock clock;

    public JdbcSourceStore(DataSource dataSource) {
        this(dataSource, Clock.systemUTC());
    }

    public JdbcSourceStore(DataSource dataSource, Clock clock) {
        this.dataSource = dataSource;
        this.clock = clock;
    }

    @Override
    public void save(String deliveryId, PullRequestSource source) {
        try (Connection c = dataSource.getConnection()) {
            if (read(c, deliveryId).isPresent()) {
                return;
            }
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO analysis_run_source (delivery_id, head_repository, "
                    + "head_repository_id, base_repository_id, created_at) VALUES (?,?,?,?,?)")) {
                ps.setString(1, deliveryId);
                ps.setString(2, source.headRepository());
                setLong(ps, 3, source.headRepositoryId());
                setLong(ps, 4, source.baseRepositoryId());
                ps.setTimestamp(5, Timestamp.from(clock.instant()));
                ps.executeUpdate();
            } catch (SQLException duplicate) {
                // a concurrent writer stored it first: fine if it is there now, a real failure otherwise
                if (read(c, deliveryId).isEmpty()) {
                    throw duplicate;
                }
            }
        } catch (SQLException e) {
            throw new StoreException("Could not store the source of delivery " + deliveryId, e);
        }
    }

    @Override
    public Optional<PullRequestSource> find(String deliveryId) {
        try (Connection c = dataSource.getConnection()) {
            return read(c, deliveryId);
        } catch (SQLException e) {
            throw new StoreException("Could not read the source of delivery " + deliveryId, e);
        }
    }

    private static void setLong(PreparedStatement ps, int index, Long value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.BIGINT);
        } else {
            ps.setLong(index, value);
        }
    }

    private static Optional<PullRequestSource> read(Connection c, String deliveryId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT head_repository, head_repository_id, base_repository_id "
                + "FROM analysis_run_source WHERE delivery_id = ?")) {
            ps.setString(1, deliveryId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                long head = rs.getLong(2);
                Long headId = rs.wasNull() ? null : head;
                long base = rs.getLong(3);
                Long baseId = rs.wasNull() ? null : base;
                return Optional.of(new PullRequestSource(rs.getString(1), headId, baseId));
            }
        }
    }
}
