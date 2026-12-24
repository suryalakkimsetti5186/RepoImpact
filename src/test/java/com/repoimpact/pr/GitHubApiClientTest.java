package com.repoimpact.pr;

import com.repoimpact.pr.GitHubApiException.Kind;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The client against a local fake server: our HTTP behaviour, not GitHub's. */
class GitHubApiClientTest {

    private static final String TOKEN = "ghp_SECRETTOKENVALUE1234567890abcdef";
    private static final long NOW = 1_000_000L;

    private final List<Long> sleeps = new ArrayList<>();

    private GitHubApiClient client(FakeGitHub gh, String base, String token, int attempts, Duration request) {
        return new GitHubApiClient(base == null ? gh.baseUrl() : base, token, Duration.ofSeconds(2), request, attempts,
                Duration.ofSeconds(10), sleeps::add, () -> NOW);
    }

    private GitHubApiClient client(FakeGitHub gh) {
        return client(gh, null, TOKEN, 3, Duration.ofSeconds(5));
    }

    private static Deadline budget() {
        return Deadline.after(Duration.ofSeconds(20));
    }

    @FunctionalInterface
    private interface Call {
        void run() throws Throwable;
    }

    private static GitHubApiException failure(Call call) {
        return assertThrows(GitHubApiException.class, call::run);
    }

    // ------------------------------------------------------------------ requests

    @Test
    void createPostsTheBodyWithTheExpectedHeaders() throws Exception {
        try (FakeGitHub gh = new FakeGitHub()) {
            gh.reply(201, FakeGitHub.comment(77, "hello \"world\"\nline2"));
            RemoteComment c = client(gh).create("acme/shop", 3, "hello \"world\"\nline2", budget());
            assertEquals(77, c.id());
            assertEquals("https://example.test/c/77", c.htmlUrl());
            assertEquals("hello \"world\"\nline2", c.body());
            FakeGitHub.Seen s = gh.seen.get(0);
            assertEquals("POST", s.method());
            assertEquals("/repos/acme/shop/issues/3/comments", s.pathAndQuery());
            assertEquals("Bearer " + TOKEN, s.headers().get("authorization"));
            assertEquals("application/vnd.github+json", s.headers().get("accept"));
            assertEquals("2022-11-28", s.headers().get("x-github-api-version"));
            assertEquals("RepoImpact", s.headers().get("user-agent"));
            assertTrue(s.headers().get("content-type").startsWith("application/json"));
            assertEquals("{\"body\":\"hello \\\"world\\\"\\nline2\"}", s.body());
        }
    }

    @Test
    void updatePatchesTheCommentById() throws Exception {
        try (FakeGitHub gh = new FakeGitHub()) {
            gh.reply(200, FakeGitHub.comment(42, "new"));
            assertEquals(42, client(gh).update("acme/shop", 42, "new", budget()).id());
            assertEquals("PATCH", gh.seen.get(0).method());
            assertEquals("/repos/acme/shop/issues/comments/42", gh.seen.get(0).pathAndQuery());
        }
    }

    @Test
    void listFollowsPagesUntilAShortPage() throws Exception {
        try (FakeGitHub gh = new FakeGitHub()) {
            gh.reply(200, FakeGitHub.comments(100, 1)).reply(200, FakeGitHub.comments(5, 101));
            List<RemoteComment> all = client(gh).listComments("acme/shop", 3, budget());
            assertEquals(105, all.size());
            assertEquals(1, all.get(0).id());
            assertEquals(105, all.get(104).id());
            assertEquals("/repos/acme/shop/issues/3/comments?per_page=100&page=1", gh.seen.get(0).pathAndQuery());
            assertEquals("/repos/acme/shop/issues/3/comments?per_page=100&page=2", gh.seen.get(1).pathAndQuery());
            assertEquals("GET", gh.seen.get(0).method());
        }
    }

    @Test
    void gitHubEnterpriseBasePathIsRespected() throws Exception {
        try (FakeGitHub gh = new FakeGitHub()) {
            gh.reply(200, "[]");
            client(gh, gh.baseUrl() + "/api/v3/", TOKEN, 3, Duration.ofSeconds(5)).listComments("acme/shop", 3, budget());
            assertEquals("/api/v3/repos/acme/shop/issues/3/comments?per_page=100&page=1", gh.seen.get(0).pathAndQuery());
        }
    }

    @Test
    void anOverlongListIsRefusedInsteadOfGuessing() throws Exception {
        try (FakeGitHub gh = new FakeGitHub()) {
            gh.always(new FakeGitHub.Reply(200, Map.of(), FakeGitHub.comments(100, 1), 0));
            assertEquals(Kind.TOO_MANY_COMMENTS, failure(() -> client(gh).listComments("acme/shop", 3, budget())).kind());
            assertEquals(50, gh.seen.size());
        }
    }

    // ------------------------------------------------------------------ permanent failures

    @Test
    void permanentHttpErrorsAreClassifiedAndNeverRetried() throws Exception {
        Map<Integer, Kind> expected = Map.of(401, Kind.UNAUTHORIZED, 403, Kind.FORBIDDEN, 404, Kind.NOT_FOUND, 422, Kind.REJECTED);
        for (Map.Entry<Integer, Kind> e : expected.entrySet()) {
            try (FakeGitHub gh = new FakeGitHub()) {
                gh.reply(e.getKey(), "{\"message\":\"nope\"}");
                GitHubApiException ex = failure(() -> client(gh).create("acme/shop", 3, "x", budget()));
                assertEquals(e.getValue(), ex.kind(), "status " + e.getKey());
                assertEquals(e.getKey().intValue(), ex.httpStatus());
                assertEquals(1, gh.seen.size(), "no retry for " + e.getKey());
                assertFalse(ex.kind().retryLater());
            }
        }
        assertTrue(sleeps.isEmpty());
    }

    @Test
    void theTokenIsNeverInAnErrorEvenIfGitHubEchoesIt() throws Exception {
        try (FakeGitHub gh = new FakeGitHub()) {
            gh.reply(401, "{\"message\":\"Bad credentials for " + TOKEN + " and Bearer abcdefghijklmnop\"}");
            GitHubApiException ex = failure(() -> client(gh).create("acme/shop", 3, "x", budget()));
            assertFalse(ex.getMessage().contains(TOKEN));
            assertFalse(ex.getMessage().contains("abcdefghijklmnop"));
            assertTrue(ex.getMessage().contains("401"));
        }
    }

    @Test
    void withoutATokenNothingIsSent() throws Exception {
        try (FakeGitHub gh = new FakeGitHub()) {
            GitHubApiException ex = failure(() -> client(gh, null, "  ", 3, Duration.ofSeconds(5)).create("acme/shop", 3, "x", budget()));
            assertEquals(Kind.NOT_CONFIGURED, ex.kind());
            assertTrue(gh.seen.isEmpty());
        }
    }

    @Test
    void redirectsAreNeverFollowedSoTheTokenCannotLeaveTheHost() throws Exception {
        try (FakeGitHub gh = new FakeGitHub();
             FakeGitHub other = new FakeGitHub()) {
            gh.reply(302, Map.of("Location", other.baseUrl() + "/steal"), "");
            GitHubApiException ex = failure(() -> client(gh).create("acme/shop", 3, "x", budget()));
            assertEquals(Kind.REJECTED, ex.kind());
            assertTrue(other.seen.isEmpty(), "the redirect target was never contacted");
        }
    }

    @Test
    void badAnswersAreInvalidResponses() throws Exception {
        try (FakeGitHub gh = new FakeGitHub()) {
            gh.reply(201, "this is not json");
            assertEquals(Kind.INVALID_RESPONSE, failure(() -> client(gh).create("acme/shop", 3, "x", budget())).kind());
        }
        try (FakeGitHub gh = new FakeGitHub()) {
            gh.reply(200, "{\"not\":\"a list\"}");
            assertEquals(Kind.INVALID_RESPONSE, failure(() -> client(gh).listComments("acme/shop", 3, budget())).kind());
        }
        try (FakeGitHub gh = new FakeGitHub()) {
            gh.reply(201, "{\"no_id\":true}");
            assertEquals(Kind.INVALID_RESPONSE, failure(() -> client(gh).create("acme/shop", 3, "x", budget())).kind());
        }
        try (FakeGitHub gh = new FakeGitHub()) {
            gh.reply(200, "[\"" + "x".repeat(5 * 1024 * 1024) + "\"]");
            assertEquals(Kind.INVALID_RESPONSE, failure(() -> client(gh).listComments("acme/shop", 3, budget())).kind());
        }
    }

    // ------------------------------------------------------------------ temporary failures and rate limits

    @Test
    void aServerErrorIsRetriedWithBackoffAndThenSucceeds() throws Exception {
        try (FakeGitHub gh = new FakeGitHub()) {
            gh.reply(502, "{}").reply(500, "{}").reply(201, FakeGitHub.comment(9, "ok"));
            assertEquals(9, client(gh).create("acme/shop", 3, "ok", budget()).id());
            assertEquals(3, gh.seen.size());
            assertEquals(List.of(250L, 500L), sleeps);
        }
    }

    @Test
    void persistentServerErrorsEndAsATemporaryFailureAfterTheAllowedAttempts() throws Exception {
        try (FakeGitHub gh = new FakeGitHub()) {
            gh.always(new FakeGitHub.Reply(503, Map.of(), "{\"message\":\"down\"}", 0));
            GitHubApiException ex = failure(() -> client(gh).create("acme/shop", 3, "x", budget()));
            assertEquals(Kind.TEMPORARY_FAILURE, ex.kind());
            assertTrue(ex.kind().retryLater());
            assertEquals(3, gh.seen.size());
        }
    }

    @Test
    void aRateLimitWithRetryAfterIsWaitedOutWhenShort() throws Exception {
        try (FakeGitHub gh = new FakeGitHub()) {
            gh.reply(429, Map.of("Retry-After", "2"), "{}").reply(201, FakeGitHub.comment(5, "ok"));
            assertEquals(5, client(gh).create("acme/shop", 3, "ok", budget()).id());
            assertEquals(List.of(2000L), sleeps);
        }
    }

    @Test
    void aPrimaryRateLimitUsesTheResetTime() throws Exception {
        try (FakeGitHub gh = new FakeGitHub()) {
            gh.reply(403, Map.of("X-RateLimit-Remaining", "0", "X-RateLimit-Reset", String.valueOf(NOW + 4)), "{\"message\":\"API rate limit exceeded\"}")
                    .reply(201, FakeGitHub.comment(5, "ok"));
            assertEquals(5, client(gh).create("acme/shop", 3, "ok", budget()).id());
            assertEquals(List.of(4000L), sleeps);
        }
    }

    @Test
    void aSecondaryRateLimitMessageCountsAsARateLimit() throws Exception {
        try (FakeGitHub gh = new FakeGitHub()) {
            gh.reply(403, "{\"message\":\"You have exceeded a secondary rate limit.\"}").reply(201, FakeGitHub.comment(5, "ok"));
            assertEquals(5, client(gh).create("acme/shop", 3, "ok", budget()).id());
            assertEquals(1, sleeps.size());
        }
    }

    @Test
    void aRateLimitLongerThanTheAllowedWaitFailsAtOnceWithTheRetryTime() throws Exception {
        try (FakeGitHub gh = new FakeGitHub()) {
            gh.reply(429, Map.of("Retry-After", "300"), "{}");
            GitHubApiException ex = failure(() -> client(gh).create("acme/shop", 3, "x", budget()));
            assertEquals(Kind.RATE_LIMITED, ex.kind());
            assertEquals(300, ex.retryAfterSeconds());
            assertTrue(ex.kind().retryLater());
            assertEquals(1, gh.seen.size());
            assertTrue(sleeps.isEmpty());
        }
    }

    @Test
    void aWaitThatDoesNotFitTheBudgetIsNotStarted() throws Exception {
        try (FakeGitHub gh = new FakeGitHub()) {
            gh.reply(429, Map.of("Retry-After", "5"), "{}");
            Deadline tight = Deadline.after(Duration.ofSeconds(2));
            assertEquals(Kind.RATE_LIMITED, failure(() -> client(gh).create("acme/shop", 3, "x", tight)).kind());
            assertTrue(sleeps.isEmpty());
        }
    }

    @Test
    void anUnreachableServerIsATemporaryFailureWithoutDetailsOfTheToken() throws Exception {
        int port;
        try (FakeGitHub gh = new FakeGitHub()) {
            port = gh.port();
        }
        GitHubApiClient c = new GitHubApiClient("http://127.0.0.1:" + port, TOKEN, Duration.ofSeconds(1), Duration.ofSeconds(1), 2,
                Duration.ofSeconds(10), sleeps::add, () -> NOW);
        GitHubApiException ex = failure(() -> c.create("acme/shop", 3, "x", budget()));
        assertEquals(Kind.TEMPORARY_FAILURE, ex.kind());
        assertFalse(ex.getMessage().contains(TOKEN));
        assertEquals(1, sleeps.size(), "one retry between two attempts");
    }

    @Test
    void aSlowServerTimesOut() throws Exception {
        try (FakeGitHub gh = new FakeGitHub()) {
            gh.always(new FakeGitHub.Reply(201, Map.of(), FakeGitHub.comment(1, "x"), 1500));
            GitHubApiException ex = failure(() -> client(gh, null, TOKEN, 1, Duration.ofMillis(300)).create("acme/shop", 3, "x", budget()));
            assertEquals(Kind.TEMPORARY_FAILURE, ex.kind());
        }
    }

    @Test
    void anExpiredBudgetMakesNoRequest() throws Exception {
        try (FakeGitHub gh = new FakeGitHub()) {
            Deadline expired = Deadline.after(Duration.ZERO);
            assertEquals(Kind.TEMPORARY_FAILURE, failure(() -> client(gh).create("acme/shop", 3, "x", expired)).kind());
            assertTrue(gh.seen.isEmpty());
        }
    }

    @Test
    void anInterruptedWaitStopsCleanlyAndKeepsTheInterruptFlag() throws Exception {
        try (FakeGitHub gh = new FakeGitHub()) {
            gh.reply(500, "{}");
            GitHubApiClient c = new GitHubApiClient(gh.baseUrl(), TOKEN, Duration.ofSeconds(2), Duration.ofSeconds(5), 3,
                    Duration.ofSeconds(10), millis -> {
                        throw new InterruptedException();
                    }, () -> NOW);
            GitHubApiException ex = failure(() -> c.create("acme/shop", 3, "x", budget()));
            assertEquals(Kind.TEMPORARY_FAILURE, ex.kind());
            assertTrue(Thread.interrupted(), "the interrupt flag was restored");
        }
    }

    // ------------------------------------------------------------------ input checks

    @Test
    void theBaseUrlMustBeHttpsOrLoopback() {
        assertEquals("https://api.github.com", GitHubApiClient.validateBase("https://api.github.com/"));
        assertEquals("https://ghe.example.com/api/v3", GitHubApiClient.validateBase(" https://ghe.example.com/api/v3 "));
        assertEquals("http://localhost:8080", GitHubApiClient.validateBase("http://localhost:8080"));
        for (String bad : new String[]{"http://api.github.com", "ftp://x", "https://user:pw@api.github.com", "https://", "",
                null, "https://api.github.com?x=1", "not a url", "http://evil.example.com"}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> GitHubApiClient.validateBase(bad));
            assertTrue(bad == null || !e.getMessage().contains("pw"));
        }
    }

    @Test
    void repositoryNamesNumbersAndBodiesAreChecked() throws Exception {
        try (FakeGitHub gh = new FakeGitHub()) {
            GitHubApiClient c = client(gh);
            for (String bad : new String[]{"../x/y", "acme", "acme/shop/extra", "acme/sh op", "acme/..", null, "a/b?x=1"}) {
                assertThrows(IllegalArgumentException.class, () -> c.create(bad, 3, "x", budget()), String.valueOf(bad));
            }
            assertThrows(IllegalArgumentException.class, () -> c.create("acme/shop", 0, "x", budget()));
            assertThrows(IllegalArgumentException.class, () -> c.create("acme/shop", 3, "", budget()));
            assertThrows(IllegalArgumentException.class, () -> c.create("acme/shop", 3, "x".repeat(65_537), budget()));
            assertThrows(IllegalArgumentException.class, () -> c.update("acme/shop", 0, "x", budget()));
            assertTrue(gh.seen.isEmpty());
        }
    }
}
