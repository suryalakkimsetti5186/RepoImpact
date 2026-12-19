package com.repoimpact.pr;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.repoimpact.exec.Redactor;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * Minimal GitHub REST client for pull request comments (works with github.com and GitHub Enterprise Server).
 *
 * <ul>
 *   <li>The token is sent only as an {@code Authorization} header to the configured API host, redirects are never
 *       followed, and plain {@code http} is refused except for loopback addresses (tests).</li>
 *   <li>Every failure becomes a {@link GitHubApiException} whose message is redacted and never contains the token.</li>
 *   <li>Rate limits ({@code Retry-After}, {@code X-RateLimit-Reset}) are waited out only while the caller's
 *       {@link Deadline} allows; otherwise the call fails with RATE_LIMITED and the time to retry.</li>
 *   <li>5xx answers and network errors are retried a limited number of times.</li>
 * </ul>
 */
public class GitHubApiClient implements PullRequestCommentApi {

    /** Sleeps; replaceable so tests need not wait. */
    public interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    private static final Pattern REPOSITORY = Pattern.compile("[A-Za-z0-9_.-]{1,100}/[A-Za-z0-9_.-]{1,100}");
    private static final int PAGE_SIZE = 100;
    private static final int MAX_PAGES = 50;
    private static final int MAX_RESPONSE_BYTES = 4 * 1024 * 1024;
    private static final int MAX_BODY_CHARS = 65_536;

    private static final ObjectMapper JSON = new ObjectMapper();

    private final String apiBase;
    private final String token;
    private final HttpClient http;
    private final Duration requestTimeout;
    private final int maxAttempts;
    private final long maxRateLimitWaitMillis;
    private final Sleeper sleeper;
    private final LongSupplier epochSeconds;
    private final Redactor redactor;

    /**
     * @param apiBase        {@code https://api.github.com} or {@code https://HOST/api/v3}
     * @param token          may be blank; every call then fails with NOT_CONFIGURED before any request
     * @param maxRateLimitWait the longest single wait for a rate limit to lift
     */
    public GitHubApiClient(String apiBase, String token, Duration connectTimeout, Duration requestTimeout,
                           int maxAttempts, Duration maxRateLimitWait) {
        this(apiBase, token, connectTimeout, requestTimeout, maxAttempts, maxRateLimitWait, Thread::sleep,
                () -> System.currentTimeMillis() / 1000);
    }

    GitHubApiClient(String apiBase, String token, Duration connectTimeout, Duration requestTimeout, int maxAttempts,
                    Duration maxRateLimitWait, Sleeper sleeper, LongSupplier epochSeconds) {
        this.apiBase = validateBase(apiBase);
        this.token = token == null ? "" : token.trim();
        this.http = HttpClient.newBuilder().connectTimeout(connectTimeout).followRedirects(HttpClient.Redirect.NEVER).build();
        this.requestTimeout = requestTimeout;
        this.maxAttempts = Math.max(1, maxAttempts);
        this.maxRateLimitWaitMillis = maxRateLimitWait.toMillis();
        this.sleeper = sleeper;
        this.epochSeconds = epochSeconds;
        this.redactor = new Redactor(List.of(this.token));
    }

    /** Refuses anything but https, or http to a loopback host; strips a trailing slash. */
    static String validateBase(String base) {
        if (base == null || base.isBlank()) {
            throw new IllegalArgumentException("The GitHub API base URL is not set");
        }
        URI uri;
        try {
            uri = URI.create(base.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("The GitHub API base URL is not a valid URL");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        boolean loopback = host.equals("localhost") || host.equals("127.0.0.1") || host.equals("[::1]") || host.equals("::1");
        if (host.isEmpty() || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                || !(scheme.equals("https") || scheme.equals("http") && loopback)) {
            throw new IllegalArgumentException("The GitHub API base URL must be an https URL without credentials");
        }
        String s = base.trim();
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    // ------------------------------------------------------------------ operations

    @Override
    public List<RemoteComment> listComments(String repository, int prNumber, Deadline deadline) throws GitHubApiException {
        String path = commentsPath(repository, prNumber);
        List<RemoteComment> all = new ArrayList<>();
        for (int page = 1; page <= MAX_PAGES; page++) {
            JsonNode array = send("GET", path + "?per_page=" + PAGE_SIZE + "&page=" + page, null, deadline);
            if (!array.isArray()) {
                throw new GitHubApiException(GitHubApiException.Kind.INVALID_RESPONSE, "GitHub returned an unexpected list of comments");
            }
            for (JsonNode c : array) {
                all.add(toComment(c));
            }
            if (array.size() < PAGE_SIZE) {
                return all;
            }
        }
        throw new GitHubApiException(GitHubApiException.Kind.TOO_MANY_COMMENTS,
                "The pull request has too many comments to search for an existing report safely");
    }

    @Override
    public RemoteComment create(String repository, int prNumber, String body, Deadline deadline) throws GitHubApiException {
        return toComment(send("POST", commentsPath(repository, prNumber), bodyJson(body), deadline));
    }

    @Override
    public RemoteComment update(String repository, long commentId, String body, Deadline deadline) throws GitHubApiException {
        if (commentId <= 0) {
            throw new IllegalArgumentException("invalid comment id");
        }
        return toComment(send("PATCH", "/repos/" + checkedRepository(repository) + "/issues/comments/" + commentId,
                bodyJson(body), deadline));
    }

    // ------------------------------------------------------------------ internals

    private static String checkedRepository(String repository) {
        if (repository == null || !REPOSITORY.matcher(repository).matches() || repository.contains("..")) {
            throw new IllegalArgumentException("invalid repository name");
        }
        return repository;
    }

    private static String commentsPath(String repository, int prNumber) {
        if (prNumber <= 0) {
            throw new IllegalArgumentException("invalid pull request number");
        }
        return "/repos/" + checkedRepository(repository) + "/issues/" + prNumber + "/comments";
    }

    private static String bodyJson(String body) {
        if (body == null || body.isEmpty() || body.length() > MAX_BODY_CHARS) {
            throw new IllegalArgumentException("comment body must be 1 to " + MAX_BODY_CHARS + " characters");
        }
        try {
            return JSON.writeValueAsString(Map.of("body", body));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static RemoteComment toComment(JsonNode n) throws GitHubApiException {
        if (n == null || !n.isObject() || !n.path("id").canConvertToLong()) {
            throw new GitHubApiException(GitHubApiException.Kind.INVALID_RESPONSE, "GitHub returned an unexpected comment");
        }
        JsonNode body = n.path("body");
        JsonNode url = n.path("html_url");
        return new RemoteComment(n.path("id").asLong(), body.isTextual() ? body.asText() : null,
                url.isTextual() ? url.asText() : null);
    }

    private JsonNode send(String method, String path, String json, Deadline deadline) throws GitHubApiException {
        if (token.isEmpty()) {
            throw new GitHubApiException(GitHubApiException.Kind.NOT_CONFIGURED, "No GitHub token is configured for comments");
        }
        GitHubApiException last = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            if (deadline.expired()) {
                throw last != null ? last : new GitHubApiException(GitHubApiException.Kind.TEMPORARY_FAILURE,
                        "The time budget for this GitHub call was used up");
            }
            try {
                return attemptOnce(method, path, json, deadline);
            } catch (GitHubApiException e) {
                last = e;
                long wait = waitBeforeRetry(e, attempt, deadline);
                if (wait < 0) {
                    throw e;
                }
                pause(wait);
            }
        }
        throw last;
    }

    /** Milliseconds to wait before the next attempt, or -1 when this failure is not worth retrying. */
    private long waitBeforeRetry(GitHubApiException e, int attempt, Deadline deadline) {
        if (attempt >= maxAttempts) {
            return -1;
        }
        long wait;
        if (e.kind() == GitHubApiException.Kind.RATE_LIMITED) {
            wait = Math.max(1, e.retryAfterSeconds()) * 1000L;
            if (wait > maxRateLimitWaitMillis) {
                return -1;
            }
        } else if (e.kind() == GitHubApiException.Kind.TEMPORARY_FAILURE) {
            wait = 250L * (1L << (attempt - 1));
        } else {
            return -1;
        }
        return wait < deadline.remainingMillis() ? wait : -1;
    }

    private void pause(long millis) throws GitHubApiException {
        try {
            sleeper.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GitHubApiException(GitHubApiException.Kind.TEMPORARY_FAILURE, "Interrupted while waiting for GitHub");
        }
    }

    private JsonNode attemptOnce(String method, String path, String json, Deadline deadline) throws GitHubApiException {
        long timeoutMillis = Math.min(requestTimeout.toMillis(), deadline.remainingMillis());
        if (timeoutMillis <= 0) {
            throw new GitHubApiException(GitHubApiException.Kind.TEMPORARY_FAILURE, "The time budget for this GitHub call was used up");
        }
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(apiBase + path))
                .timeout(Duration.ofMillis(timeoutMillis))
                .header("Authorization", "Bearer " + token)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", "RepoImpact");
        if (json == null) {
            b.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            b.header("Content-Type", "application/json");
            b.method(method, HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
        }
        HttpResponse<InputStream> response;
        try {
            response = http.send(b.build(), HttpResponse.BodyHandlers.ofInputStream());
        } catch (HttpTimeoutException e) {
            throw new GitHubApiException(GitHubApiException.Kind.TEMPORARY_FAILURE, "GitHub did not answer in time");
        } catch (IOException e) {
            throw new GitHubApiException(GitHubApiException.Kind.TEMPORARY_FAILURE,
                    "Could not reach GitHub (" + e.getClass().getSimpleName() + ")");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GitHubApiException(GitHubApiException.Kind.TEMPORARY_FAILURE, "Interrupted while calling GitHub");
        }
        String text = readLimited(response);
        int status = response.statusCode();
        if (status >= 200 && status < 300) {
            try {
                return JSON.readTree(text);
            } catch (IOException e) {
                throw new GitHubApiException(GitHubApiException.Kind.INVALID_RESPONSE, status, 0, "GitHub returned a body that is not JSON");
            }
        }
        throw failure(status, response, text);
    }

    private String readLimited(HttpResponse<InputStream> response) throws GitHubApiException {
        try (InputStream in = response.body()) {
            byte[] data = in.readNBytes(MAX_RESPONSE_BYTES + 1);
            if (data.length > MAX_RESPONSE_BYTES) {
                throw new GitHubApiException(GitHubApiException.Kind.INVALID_RESPONSE, "GitHub returned an oversized answer");
            }
            return new String(data, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new GitHubApiException(GitHubApiException.Kind.TEMPORARY_FAILURE,
                    "Could not read the answer from GitHub (" + e.getClass().getSimpleName() + ")");
        }
    }

    private GitHubApiException failure(int status, HttpResponse<?> response, String text) {
        String detail = githubMessage(text);
        String suffix = detail.isEmpty() ? "" : ": " + detail;
        if (status == 429 || status == 403 && isRateLimit(response, detail)) {
            long seconds = retryAfterSeconds(response);
            return new GitHubApiException(GitHubApiException.Kind.RATE_LIMITED, status, seconds,
                    "GitHub rate limit reached" + (seconds > 0 ? "; retry in about " + seconds + " seconds" : ""));
        }
        GitHubApiException.Kind kind;
        if (status == 401) {
            kind = GitHubApiException.Kind.UNAUTHORIZED;
        } else if (status == 403) {
            kind = GitHubApiException.Kind.FORBIDDEN;
        } else if (status == 404) {
            kind = GitHubApiException.Kind.NOT_FOUND;
        } else if (status >= 500) {
            kind = GitHubApiException.Kind.TEMPORARY_FAILURE;
        } else {
            kind = GitHubApiException.Kind.REJECTED;
        }
        return new GitHubApiException(kind, status, 0, redactor.redact("GitHub answered HTTP " + status + suffix));
    }

    private static boolean isRateLimit(HttpResponse<?> response, String detail) {
        String remaining = response.headers().firstValue("x-ratelimit-remaining").orElse("");
        return "0".equals(remaining.trim()) || response.headers().firstValue("retry-after").isPresent()
                || detail.toLowerCase(Locale.ROOT).contains("rate limit");
    }

    private long retryAfterSeconds(HttpResponse<?> response) {
        String retryAfter = response.headers().firstValue("retry-after").orElse("").trim();
        if (!retryAfter.isEmpty()) {
            try {
                return Math.max(1, Long.parseLong(retryAfter));
            } catch (NumberFormatException ignored) {
                // fall through to the reset header
            }
        }
        String reset = response.headers().firstValue("x-ratelimit-reset").orElse("").trim();
        if (!reset.isEmpty()) {
            try {
                return Math.max(1, Long.parseLong(reset) - epochSeconds.getAsLong());
            } catch (NumberFormatException ignored) {
                // unknown
            }
        }
        return 0;
    }

    /** GitHub's own error text, shortened and redacted; empty when there is none. */
    private String githubMessage(String text) {
        try {
            JsonNode m = JSON.readTree(text).path("message");
            if (m.isTextual()) {
                String s = m.asText().replaceAll("\\s+", " ").trim();
                return redactor.redact(s.length() > 200 ? s.substring(0, 200) : s);
            }
        } catch (IOException | RuntimeException ignored) {
            // not JSON: say nothing rather than echo it
        }
        return "";
    }
}
