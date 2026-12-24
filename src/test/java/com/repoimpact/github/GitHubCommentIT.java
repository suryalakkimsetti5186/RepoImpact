package com.repoimpact.github;

import com.repoimpact.it.AppProcess;
import com.repoimpact.it.AppProcess.Response;
import com.repoimpact.it.FakeGitHubApi;
import com.repoimpact.it.FakeGitHubApi.Fault;
import com.repoimpact.it.GitFixture;
import com.repoimpact.it.MySqlSupport;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pull request comments end to end: the real application and MySQL talk HTTP to a fake GitHub API on loopback that can
 * inject faults. Create, update in place, outdated analyses, restart, rate limits, server errors, dropped connections,
 * an unreachable API, bounded retries, and token hygiene.
 */
class GitHubCommentIT {

    private static final String TOKEN = "it-comment-token-0123456789";
    private static final String MARKER = "<!-- repoimpact:pr-report -->";

    private static Map<String, String> config(FakeGitHubApi api, boolean auto) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("REPOIMPACT_COMMENTS_ENABLED", "true");
        m.put("GITHUB_COMMENT_TOKEN", TOKEN);
        m.put("REPOIMPACT_GITHUB_API_URL", api.baseUrl());
        m.put("REPOIMPACT_AUTO_COMMENT", Boolean.toString(auto));
        return m;
    }

    private static long analyse(AppProcess app, GitFixture git, String delivery, String action, String sha) throws Exception {
        Response r = app.webhook("pull_request", delivery, git.pullRequestPayload(action, 3, sha));
        assertEquals("ACCEPTED", r.field("status"), r.body());
        long id = Long.parseLong(r.field("runId"));
        assertEquals("COMPLETED", app.awaitTerminal(id, 120), app.tail(30));
        return id;
    }

    @Test
    void aCommentIsCreatedOnceEditedInPlaceAndAnOutdatedAnalysisCannotOverwriteIt() throws Exception {
        MySqlSupport.Database db = MySqlSupport.newDatabase();
        Path dir = Files.createTempDirectory("ri-comment-");
        try (GitFixture git = new GitFixture(); FakeGitHubApi api = new FakeGitHubApi(TOKEN)) {
            long run1;
            long run2;
            try (AppProcess app = AppProcess.start("it-c1", db, git, dir, config(api, false))) {
                run1 = analyse(app, git, "c-1", "opened", git.head);
                Response created = app.postAdmin("/api/analyses/" + run1 + "/pr-comment");
                assertEquals(200, created.status(), created.body());
                assertEquals("POSTED", created.field("outcome"), created.body());
                assertEquals(1, api.commentBodies("acme/shop", 3).size());
                assertTrue(api.commentBodies("acme/shop", 3).get(0).startsWith(MARKER));
                long writesAfterCreate = api.writes();
                assertEquals(1, writesAfterCreate);

                assertEquals("UNCHANGED", app.postAdmin("/api/analyses/" + run1 + "/pr-comment").field("outcome"));
                assertEquals(writesAfterCreate, api.writes(), "an unchanged report sends nothing");

                git.pullRef(3, git.head2);
                run2 = analyse(app, git, "c-2", "synchronize", git.head2);
                Response updated = app.postAdmin("/api/analyses/" + run2 + "/pr-comment");
                assertEquals("UPDATED", updated.field("outcome"), updated.body());
                assertEquals(1, api.commentBodies("acme/shop", 3).size(), "the comment is edited, not duplicated");
                assertTrue(api.requests().stream().anyMatch(r -> r.method().equals("PATCH")
                        && r.path().endsWith("/issues/comments/" + api.commentId("acme/shop", 3, 0))));
                long writes = api.writes();

                Response outdated = app.postAdmin("/api/analyses/" + run1 + "/pr-comment");
                assertEquals("NOT_POSTED", outdated.field("outcome"), outdated.body());
                assertEquals(writes, api.writes(), "an older analysis never edits the comment");
                String shown = api.commentBodies("acme/shop", 3).get(0);
                assertTrue(shown.contains(git.head2.substring(0, 7)) || shown.contains(git.head2), "the comment shows the newest commit");
                for (var r : api.requests()) {
                    assertEquals("Bearer " + TOKEN, r.authorization());
                }
            }
            // after a restart the comment state comes from MySQL: no duplicate, no needless write
            try (AppProcess again = AppProcess.start("it-c1b", db, git, dir, config(api, false))) {
                long writes = api.writes();
                assertEquals("UNCHANGED", again.postAdmin("/api/analyses/" + run2 + "/pr-comment").field("outcome"));
                assertEquals(writes, api.writes());
                assertEquals(1, api.commentBodies("acme/shop", 3).size());
                assertFalse(again.logText().contains(TOKEN));
            }
        }
    }

    @Test
    void apiFailuresAreBoundedClassifiedRecordedAndNeverLeakTheToken() throws Exception {
        MySqlSupport.Database db = MySqlSupport.newDatabase();
        DataSource ds = db.dataSource();
        Path dir = Files.createTempDirectory("ri-comment-fault-");
        try (GitFixture git = new GitFixture(); FakeGitHubApi api = new FakeGitHubApi(TOKEN);
             AppProcess app = AppProcess.start("it-c2", db, git, dir, config(api, false))) {
            long run = analyse(app, git, "f-1", "opened", git.head);
            String path = "/api/analyses/" + run + "/pr-comment";

            // persistent server errors: a bounded number of attempts, then a 503 that tells the caller to come back
            api.failAlways(Fault.status(500, "{\"message\":\"boom " + TOKEN + "\"}"));
            int before = api.requests().size();
            Response down = app.postAdmin(path);
            assertEquals(503, down.status(), down.body());
            int attempts = api.requests().size() - before;
            assertTrue(attempts >= 1 && attempts <= 3, "attempts must be bounded by max-attempts (3), was " + attempts);
            assertFalse(down.body().contains(TOKEN));
            assertEquals(0, api.commentBodies("acme/shop", 3).size());

            // a long rate limit is not waited out: one request, 503 with Retry-After
            api.clearFaults();
            api.failAlways(Fault.rateLimited(120));
            before = api.requests().size();
            Response limited = app.postAdmin(path);
            assertEquals(503, limited.status(), limited.body());
            assertEquals(1, api.requests().size() - before, "a long rate limit is reported at once");
            assertNotNullAndAround(limited.retryAfter(), 120);

            // permission problems are permanent: no retry
            api.clearFaults();
            api.failAlways(Fault.status(403, "{\"message\":\"Resource not accessible by integration\"}"));
            before = api.requests().size();
            Response forbidden = app.postAdmin(path);
            assertEquals(502, forbidden.status(), forbidden.body());
            assertEquals(1, api.requests().size() - before);

            // a dropped connection is transient: retried within the bound
            api.clearFaults();
            api.failNext(Fault.drop(), Fault.drop());
            Response recovered = app.postAdmin(path);
            assertEquals(200, recovered.status(), recovered.body() + "\n" + app.tail(20));
            assertEquals("POSTED", recovered.field("outcome"));
            assertEquals(1, api.commentBodies("acme/shop", 3).size(), "retries never create a second comment");

            // the whole API unavailable
            api.close();
            git.pullRef(3, git.head2);
            long run2 = analyse(app, git, "f-2", "synchronize", git.head2);
            Response gone = app.postAdmin("/api/analyses/" + run2 + "/pr-comment");
            assertEquals(503, gone.status(), gone.body());
            assertTrue(app.alive());

            // nothing secret is stored, shown or logged
            Response state = app.get("/api/analyses/" + run2 + "/pr-comment", true);
            assertFalse(state.body().contains(TOKEN));
            assertEquals(0, MySqlSupport.queryLong(ds, "SELECT COUNT(*) FROM pr_comment_state WHERE error_message LIKE '%" + TOKEN + "%'"));
            assertEquals(0, MySqlSupport.queryLong(ds, "SELECT COUNT(*) FROM workflow_event WHERE reason LIKE '%" + TOKEN + "%'"));
            assertFalse(app.logText().contains(TOKEN), "the token never reaches the log");
        }
    }

    @Test
    void withAutoCommentOnTheReportAppearsWithoutAnyCallAndTheApiIsOnlyWrittenToOnce() throws Exception {
        MySqlSupport.Database db = MySqlSupport.newDatabase();
        Path dir = Files.createTempDirectory("ri-comment-auto-");
        try (GitFixture git = new GitFixture(); FakeGitHubApi api = new FakeGitHubApi(TOKEN);
             AppProcess app = AppProcess.start("it-c3", db, git, dir, config(api, true))) {
            analyse(app, git, "a-1", "opened", git.head);
            long end = System.nanoTime() + 150_000_000_000L;
            while (api.commentBodies("acme/shop", 3).isEmpty() && System.nanoTime() < end) {
                Thread.sleep(1000);
            }
            assertEquals(1, api.commentBodies("acme/shop", 3).size(), app.tail(40));
            assertTrue(api.commentBodies("acme/shop", 3).get(0).startsWith(MARKER));
            Thread.sleep(3000);
            assertEquals(1, api.writes(), "one create, nothing else");
        }
    }

    private static void assertNotNullAndAround(String retryAfter, long seconds) {
        assertTrue(retryAfter != null && Math.abs(Long.parseLong(retryAfter) - seconds) <= 5, "Retry-After was " + retryAfter);
    }
}
