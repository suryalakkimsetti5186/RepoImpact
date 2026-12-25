package com.repoimpact.config;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** The real probes: JDBC, the GitHub API over HTTPS, the file system and the git command. */
public final class SystemProbes implements StartupProbes {

    private static final int LOGIN_TIMEOUT_SECONDS = 5;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();

    @Override
    public DbResult connect(String url, String user, String password) {
        DriverManager.setLoginTimeout(LOGIN_TIMEOUT_SECONDS);
        try (Connection c = DriverManager.getConnection(url, user, password)) {
            return c.isValid(LOGIN_TIMEOUT_SECONDS) ? new DbResult(DbKind.OK, "") : new DbResult(DbKind.OTHER, "connection not valid");
        } catch (SQLException e) {
            return classify(e);
        } catch (RuntimeException e) {
            return new DbResult(DbKind.OTHER, e.getClass().getSimpleName());
        }
    }

    static DbResult classify(SQLException e) {
        String detail = "SQLState " + e.getSQLState() + ", code " + e.getErrorCode();
        String message = String.valueOf(e.getMessage());
        if (message.contains("No suitable driver")) {
            return new DbResult(DbKind.DRIVER_MISSING, detail);
        }
        if (e.getErrorCode() == 1045 || "28000".equals(e.getSQLState())) {
            return new DbResult(DbKind.AUTH_FAILED, detail);
        }
        if (e.getErrorCode() == 1049 || "42000".equals(e.getSQLState()) && message.contains("Unknown database")) {
            return new DbResult(DbKind.UNKNOWN_DATABASE, detail);
        }
        String state = e.getSQLState();
        if (state != null && state.startsWith("08") || causedByNetwork(e)) {
            return new DbResult(DbKind.UNREACHABLE, detail);
        }
        return new DbResult(DbKind.OTHER, detail);
    }

    private static boolean causedByNetwork(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof java.net.ConnectException || t instanceof java.net.UnknownHostException
                    || t instanceof java.net.SocketTimeoutException || t instanceof java.net.NoRouteToHostException) {
                return true;
            }
        }
        return false;
    }

    @Override
    public HttpResult get(String url, String bearerToken) throws IOException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + bearerToken)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", "repoimpact-startup-check")
                .GET().build();
        try {
            HttpResponse<Void> response = http.send(request, HttpResponse.BodyHandlers.discarding());
            Map<String, String> headers = new HashMap<>();
            response.headers().map().forEach((name, values) -> {
                if (!values.isEmpty()) {
                    headers.put(name.toLowerCase(Locale.ROOT), values.get(0));
                }
            });
            return new HttpResult(response.statusCode(), headers);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        } catch (IllegalArgumentException e) {
            throw new IOException("invalid URL");
        }
    }

    @Override
    public boolean workspaceWritable(String path) {
        try {
            Path dir = Path.of(path);
            Files.createDirectories(dir);
            Path probe = Files.createTempFile(dir, ".repoimpact-startup-", ".tmp");
            Files.deleteIfExists(probe);
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    @Override
    public boolean gitAvailable() {
        try {
            Process p = new ProcessBuilder("git", "--version").redirectErrorStream(true).start();
            p.getInputStream().transferTo(java.io.OutputStream.nullOutputStream());
            if (!p.waitFor(10, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return false;
            }
            return p.exitValue() == 0;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @Override
    public void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
