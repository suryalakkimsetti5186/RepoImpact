package com.repoimpact.it;

import com.mysql.cj.jdbc.MysqlDataSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.UUID;

/**
 * A real MySQL for the integration tests.
 *
 * <p>Where it comes from, in order:
 * <ol>
 *   <li>an existing server named by {@code REPOIMPACT_IT_MYSQL_URL} (for example {@code jdbc:mysql://localhost:3306/}), with
 *       {@code REPOIMPACT_IT_MYSQL_USER} and {@code REPOIMPACT_IT_MYSQL_PASSWORD}; the user must be able to create and drop
 *       databases. This is the fallback when Testcontainers cannot talk to Docker;</li>
 *   <li>a Testcontainers {@code mysql} container ({@code -Drepoimpact.it.mysql.image}, default {@code mysql:8.4}), started
 *       once per JVM and removed at its end.</li>
 * </ol>
 * Every test gets its own empty database with {@code schema.sql} applied twice (it must be safe to re-run at start-up).
 */
public final class MySqlSupport {

    /** Server coordinates; {@code root} is a JDBC URL ending in '/'. */
    public record Server(String root, String user, String password, String description) {
    }

    /** The production connection options (application.properties) plus what a container without TLS needs. */
    static final String PARAMS = "connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&allowPublicKeyRetrieval=true&useSSL=false";

    private static Server server;
    private static GenericContainer<?> container;
    private static String unavailable;

    private MySqlSupport() {
    }

    /** Fails (strict) or skips (lenient) the calling test when no MySQL can be had. */
    public static synchronized Server require() {
        if (server == null && unavailable == null) {
            try {
                server = start();
            } catch (Exception | LinkageError e) {
                unavailable = "no MySQL: " + ItEnvironment.abbreviate(e.getClass().getSimpleName() + ": " + e.getMessage())
                        + " (start Docker, or point REPOIMPACT_IT_MYSQL_URL/USER/PASSWORD at a MySQL server)";
            }
        }
        ItEnvironment.require(server != null, unavailable == null ? "no MySQL" : unavailable);
        return server;
    }

    private static Server start() throws Exception {
        String url = System.getenv("REPOIMPACT_IT_MYSQL_URL");
        if (url != null && !url.isBlank()) {
            String root = url.endsWith("/") ? url : url + "/";
            Server s = new Server(root, env("REPOIMPACT_IT_MYSQL_USER", "root"), env("REPOIMPACT_IT_MYSQL_PASSWORD", ""),
                    "external MySQL at " + root);
            awaitConnection(s, 30);
            return s;
        }
        if (!ItEnvironment.dockerAvailable()) {
            throw new IllegalStateException("Docker is unavailable and REPOIMPACT_IT_MYSQL_URL is not set");
        }
        String image = System.getProperty("repoimpact.it.mysql.image", "mysql:8.4");
        GenericContainer<?> c = new GenericContainer<>(image)
                .withEnv("MYSQL_ROOT_PASSWORD", "it-root")
                .withExposedPorts(3306)
                .withCommand("--character-set-server=utf8mb4", "--collation-server=utf8mb4_0900_ai_ci")
                .waitingFor(Wait.forLogMessage(".*ready for connections.*", 2).withStartupTimeout(Duration.ofMinutes(4)));
        c.start();
        container = c;
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                c.stop();
            } catch (RuntimeException ignored) {
                // the Testcontainers reaper removes it anyway
            }
        }, "it-mysql-stop"));
        Server s = new Server("jdbc:mysql://" + c.getHost() + ":" + c.getMappedPort(3306) + "/", "root", "it-root",
                "Testcontainers " + image);
        awaitConnection(s, 90);
        return s;
    }

    private static String env(String name, String dflt) {
        String v = System.getenv(name);
        return v == null ? dflt : v;
    }

    private static void awaitConnection(Server s, int seconds) throws Exception {
        long end = System.nanoTime() + seconds * 1_000_000_000L;
        SQLException last = null;
        while (System.nanoTime() < end) {
            try (Connection c = admin(s).getConnection()) {
                return;
            } catch (SQLException e) {
                last = e;
                Thread.sleep(500);
            }
        }
        throw new IllegalStateException("MySQL did not accept connections: " + (last == null ? "" : last.getMessage()));
    }

    private static MysqlDataSource admin(Server s) throws SQLException {
        MysqlDataSource ds = new MysqlDataSource();
        ds.setURL(s.root() + "?" + PARAMS);
        ds.setUser(s.user());
        ds.setPassword(s.password());
        return ds;
    }

    private static final java.util.List<Database> CREATED = new java.util.concurrent.CopyOnWriteArrayList<>();
    private static boolean hookInstalled;

    /** A new database with the production schema applied once ({@link #applySchemaTwice} proves it is re-runnable). */
    public static Database newDatabase() {
        Database db = newEmptyDatabase();
        applySchema(db.dataSource());
        return db;
    }

    /** A new database without any table, for schema upgrade tests. */
    public static Database newEmptyDatabase() {
        Server s = require();
        String name = "ri_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        try (Connection c = admin(s).getConnection(); Statement st = c.createStatement()) {
            st.execute("CREATE DATABASE " + name + " CHARACTER SET utf8mb4");
        } catch (SQLException e) {
            throw new IllegalStateException("could not create a test database", e);
        }
        Database db = new Database(s, name);
        CREATED.add(db);
        synchronized (MySqlSupport.class) {
            if (!hookInstalled) {
                hookInstalled = true;
                Runtime.getRuntime().addShutdownHook(new Thread(() -> CREATED.forEach(Database::close), "it-mysql-drop"));
            }
        }
        return db;
    }

    /** One test database. */
    public record Database(Server server, String name) implements AutoCloseable {

        public String jdbcUrl() {
            return server.root() + name + "?" + PARAMS;
        }

        public String user() {
            return server.user();
        }

        public String password() {
            return server.password();
        }

        /** A new data source on this database; each call opens its own physical connections (no pool). */
        public DataSource dataSource() {
            return dataSource("");
        }

        /** The same with extra connection properties, for example {@code "&sessionVariables=..."}. */
        public DataSource dataSource(String extraParams) {
            MysqlDataSource ds = new MysqlDataSource();
            ds.setURL(jdbcUrl() + extraParams);
            ds.setUser(server.user());
            ds.setPassword(server.password());
            return ds;
        }

        @Override
        public void close() {
            try (Connection c = admin(server).getConnection(); Statement st = c.createStatement()) {
                st.execute("DROP DATABASE IF EXISTS " + name);
            } catch (SQLException ignored) {
                // a leftover test database is harmless
            }
        }
    }

    public static void applySchema(DataSource ds) {
        try (InputStream in = MySqlSupport.class.getResourceAsStream("/schema.sql");
             Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            String sql = new String(in.readAllBytes(), StandardCharsets.UTF_8).lines()
                    .filter(l -> !l.strip().startsWith("--")).reduce("", (a, b) -> a + b + "\n");
            for (String statement : sql.split(";")) {
                if (!statement.isBlank()) {
                    st.execute(statement);
                }
            }
        } catch (IOException | SQLException e) {
            throw new IllegalStateException("schema.sql was not accepted by MySQL: " + e.getMessage(), e);
        }
    }

    /** The start-up script runs at every start: applying it again must be harmless. */
    public static void applySchemaTwice(DataSource ds) {
        applySchema(ds);
        applySchema(ds);
    }

    /** Runs one statement and returns the number of affected rows. */
    public static int update(DataSource ds, String sql) {
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            return st.executeUpdate(sql);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** First column of the first row as a long, or -1. */
    public static long queryLong(DataSource ds, String sql) {
        try (Connection c = ds.getConnection(); Statement st = c.createStatement(); java.sql.ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : -1;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** First column of the first row as text, or null. */
    public static String queryString(DataSource ds, String sql) {
        try (Connection c = ds.getConnection(); Statement st = c.createStatement(); java.sql.ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Waits (up to 15 s) until no lease row is left: a worker releases its lease just after it stores its result. */
    public static void awaitNoLeases(DataSource ds) {
        long deadline = System.nanoTime() + 15_000_000_000L;
        try {
            while (queryLong(ds, "SELECT COUNT(*) FROM run_lease") != 0 && System.nanoTime() < deadline) {
                Thread.sleep(200);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        long left = queryLong(ds, "SELECT COUNT(*) FROM run_lease");
        if (left != 0) {
            throw new AssertionError("no lease is left behind, but " + left + " remain: "
                    + queryString(ds, "SELECT GROUP_CONCAT(lease_key) FROM run_lease"));
        }
    }
}
