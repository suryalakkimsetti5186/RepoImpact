package com.repoimpact.it;

import com.repoimpact.github.WebhookSignature;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One real RepoImpact application: the packaged jar started as its own operating system process, talking to the
 * MySQL it is given and cloning from a local git folder. Used by the multi-instance and crash tests.
 */
public final class AppProcess implements AutoCloseable {

    public static final String SECRET = "it-webhook-secret";
    public static final String ADMIN = "admin";
    public static final String ADMIN_PASSWORD = "it-admin-password";
    private static final String ADMIN_HASH = new BCryptPasswordEncoder().encode(ADMIN_PASSWORD);
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public record Response(int status, String body, String retryAfter) {
        public Response(int status, String body) {
            this(status, body, null);
        }

        public String field(String name) {
            Matcher m = Pattern.compile("\"" + name + "\"\\s*:\\s*(?:\"([^\"]*)\"|([-0-9.]+|true|false|null))").matcher(body);
            return m.find() ? (m.group(1) != null ? m.group(1) : m.group(2)) : null;
        }
    }

    public final String instanceId;
    public final int port;
    private final Process process;
    private final Path log;

    private AppProcess(String instanceId, int port, Process process, Path log) {
        this.instanceId = instanceId;
        this.port = port;
        this.process = process;
        this.log = log;
    }

    /** The packaged jar, or a strict failure / skip when it has not been built (the integration profile builds it first). */
    public static Path jar() {
        String p = System.getProperty("repoimpact.it.jar");
        Path jar = p == null ? null : Path.of(p);
        ItEnvironment.require(jar != null && Files.isRegularFile(jar),
                "the packaged application jar is missing; run mvn -Pintegration clean verify (package runs before the ITs)");
        return jar;
    }

    public static int freePort() throws IOException {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    /** Starts the application and waits until it answers HTTP. {@code extra} are environment overrides. */
    public static AppProcess start(String instanceId, MySqlSupport.Database db, GitFixture git, Path dir,
                                   Map<String, String> extra) throws Exception {
        int port = freePort();
        Path log = dir.resolve(instanceId + "-" + port + ".log");
        Path workspace = Files.createDirectories(dir.resolve("workspace-" + instanceId));
        Path java = Path.of(System.getProperty("java.home"), "bin", ItEnvironment.isWindows() ? "java.exe" : "java");
        ProcessBuilder pb = new ProcessBuilder(java.toString(), "-Xmx384m", "-jar", jar().toString(),
                "--server.port=" + port, "--spring.main.banner-mode=off");
        Map<String, String> env = pb.environment();
        Map<String, String> cfg = new LinkedHashMap<>();
        cfg.put("REPOIMPACT_DB_URL", db.jdbcUrl());
        cfg.put("REPOIMPACT_DB_USER", db.user());
        cfg.put("REPOIMPACT_DB_PASSWORD", db.password());
        cfg.put("GITHUB_WEBHOOK_SECRET", SECRET);
        cfg.put("REPOIMPACT_GITHUB_BASE_URL", git.baseUrl());
        cfg.put("REPOIMPACT_ALLOWED_REPOS", "acme/shop");
        cfg.put("REPOIMPACT_WORKSPACE", workspace.toString());
        cfg.put("REPOIMPACT_INSTANCE_ID", instanceId);
        cfg.put("REPOIMPACT_ADMIN_USERNAME", ADMIN);
        cfg.put("REPOIMPACT_ADMIN_PASSWORD_HASH", ADMIN_HASH);
        cfg.put("REPOIMPACT_LEASE_TTL_SECONDS", "6");
        cfg.put("REPOIMPACT_LEASE_HEARTBEAT_SECONDS", "2");
        cfg.put("REPOIMPACT_LEASE_RECOVERY_INTERVAL_SECONDS", "5"); // the minimum the settings allow
        cfg.put("REPOIMPACT_LEASE_ORPHAN_GRACE_SECONDS", "10"); // must be at least the ttl
        cfg.put("GITHUB_TOKEN", "");
        cfg.put("REPOIMPACT_EXECUTION_ENABLED", "false");
        cfg.put("REPOIMPACT_COMMENTS_ENABLED", "false");
        // Phase 8: the start-up GitHub network check is switched off here (the ITs use fake tokens and a fake API).
        // Database, administrator and webhook checks still run on every start.
        cfg.put("REPOIMPACT_STARTUP_CHECK_GITHUB", "false");
        cfg.putAll(extra);
        env.putAll(cfg);
        pb.redirectErrorStream(true).redirectOutput(log.toFile());
        AppProcess app = new AppProcess(instanceId, port, pb.start(), log);
        app.awaitUp(120);
        return app;
    }

    private void awaitUp(int seconds) throws Exception {
        long end = System.nanoTime() + seconds * 1_000_000_000L;
        while (System.nanoTime() < end) {
            if (!process.isAlive()) {
                throw new IllegalStateException("instance " + instanceId + " exited with " + process.exitValue()
                        + "; log tail:\n" + tail(40));
            }
            try {
                if (get("/api/analyses", false).status() > 0) {
                    return;
                }
            } catch (IOException e) {
                // not listening yet
            }
            Thread.sleep(500);
        }
        throw new IllegalStateException("instance " + instanceId + " did not come up in " + seconds + " s; log tail:\n" + tail(40));
    }

    public Response get(String path, boolean admin) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(20)).GET();
        if (admin) {
            b.header("Authorization", "Basic " + Base64.getEncoder().encodeToString((ADMIN + ":" + ADMIN_PASSWORD).getBytes(StandardCharsets.UTF_8)));
        }
        HttpResponse<String> r = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
        return new Response(r.statusCode(), r.body());
    }

    /** A state-changing admin call (needs the CSRF cookie that every authenticated GET hands out). */
    public Response postAdmin(String path) throws Exception {
        String auth = "Basic " + Base64.getEncoder().encodeToString((ADMIN + ":" + ADMIN_PASSWORD).getBytes(StandardCharsets.UTF_8));
        HttpRequest probe = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/analyses")).timeout(Duration.ofSeconds(20))
                .header("Authorization", auth).GET().build();
        HttpResponse<String> first = HTTP.send(probe, HttpResponse.BodyHandlers.ofString());
        String token = null;
        for (String cookie : first.headers().allValues("Set-Cookie")) {
            if (cookie.startsWith("XSRF-TOKEN=")) {
                token = cookie.substring("XSRF-TOKEN=".length()).split(";")[0];
            }
        }
        if (token == null) {
            throw new IllegalStateException("no CSRF cookie was issued");
        }
        HttpRequest post = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(60))
                .header("Authorization", auth).header("Cookie", "XSRF-TOKEN=" + token).header("X-XSRF-TOKEN", token)
                .POST(HttpRequest.BodyPublishers.noBody()).build();
        HttpResponse<String> r = HTTP.send(post, HttpResponse.BodyHandlers.ofString());
        return new Response(r.statusCode(), r.body(), r.headers().firstValue("Retry-After").orElse(null));
    }

    /** Posts a webhook signed with the shared secret, as GitHub would. */
    public Response webhook(String event, String delivery, String body) throws Exception {
        return webhook(event, delivery, body, WebhookSignature.sign(SECRET, body.getBytes(StandardCharsets.UTF_8)));
    }

    public Response webhook(String event, String delivery, String body, String signature) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/webhooks/github"))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .header("X-GitHub-Event", event)
                .header("X-GitHub-Delivery", delivery)
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (signature != null) {
            b.header("X-Hub-Signature-256", signature);
        }
        HttpResponse<String> r = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
        return new Response(r.statusCode(), r.body());
    }

    /** Polls the analysis until its status is one of the terminal ones; returns it, or the last seen status on timeout. */
    public String awaitTerminal(long runId, int seconds) throws Exception {
        long end = System.nanoTime() + seconds * 1_000_000_000L;
        String status = null;
        while (System.nanoTime() < end) {
            Response r = get("/api/analyses/" + runId, true);
            status = r.field("status");
            if ("COMPLETED".equals(status) || "FAILED".equals(status) || "INTERRUPTED".equals(status) || "CANCELLED".equals(status)) {
                return status;
            }
            Thread.sleep(500);
        }
        return status;
    }

    public boolean alive() {
        return process.isAlive();
    }

    /** kill -9: no shutdown hooks, no lease release. */
    public void kill() throws InterruptedException {
        process.destroyForcibly();
        process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** SIGTERM / graceful stop: Spring shuts down and releases leases. */
    public void stop() throws InterruptedException {
        process.destroy();
        if (!process.waitFor(60, java.util.concurrent.TimeUnit.SECONDS)) {
            kill();
        }
    }

    public String tail(int lines) {
        try {
            var all = Files.readAllLines(log, StandardCharsets.UTF_8);
            return String.join("\n", all.subList(Math.max(0, all.size() - lines), all.size()));
        } catch (IOException e) {
            return "(no log)";
        }
    }

    public String logText() {
        try {
            return Files.readString(log, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    @Override
    public void close() throws InterruptedException {
        if (alive()) {
            stop();
        }
        keepLog();
    }

    /** Copies this instance's log to target/it-logs so a failed run can be diagnosed afterwards (logs are redacted). */
    private void keepLog() {
        try {
            Path out = Path.of("target", "it-logs");
            Files.createDirectories(out);
            Files.copy(log, out.resolve(log.getFileName().toString()), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException e) {
            // diagnostics only
        }
    }

    /** One line per analysis run: id, status and error, for failure messages. */
    public static String runs(javax.sql.DataSource ds) {
        StringBuilder sb = new StringBuilder();
        try (var c = ds.getConnection(); var st = c.createStatement();
             var rs = st.executeQuery("SELECT id, status, error_message FROM analysis_run ORDER BY id")) {
            while (rs.next()) {
                sb.append(rs.getLong(1)).append(' ').append(rs.getString(2)).append(' ').append(rs.getString(3)).append('\n');
            }
        } catch (Exception e) {
            sb.append("(runs unavailable: ").append(e.getClass().getSimpleName()).append(')');
        }
        return sb.toString();
    }
}
