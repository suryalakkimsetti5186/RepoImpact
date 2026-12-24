package com.repoimpact.github;

import com.repoimpact.it.AppProcess;
import com.repoimpact.it.AppProcess.Response;
import com.repoimpact.it.GitFixture;
import com.repoimpact.it.MySqlSupport;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Offline replay of signed GitHub deliveries against the real application (packaged jar, real MySQL, a local git folder
 * standing in for GitHub): HMAC verification, duplicate delivery protection, pull request event handling, repository and
 * commit retrieval, and the automatic analysis that follows. No network access and no credentials are involved.
 */
class GitHubWebhookReplayIT {

    @Test
    void signaturesAreVerifiedOnTheRawBodyAndAForgedOrMissingOneCreatesNothing() throws Exception {
        MySqlSupport.Database db = MySqlSupport.newDatabase();
        Path dir = Files.createTempDirectory("ri-hmac-");
        try (GitFixture git = new GitFixture(); AppProcess app = AppProcess.start("it-hmac", db, git, dir, Map.of())) {
            String body = git.pullRequestPayload("opened", 3, git.head);
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            assertEquals(401, app.webhook("pull_request", "h1", body, WebhookSignature.sign("wrong", bytes)).status());
            assertEquals(401, app.webhook("pull_request", "h2", body, null).status());
            assertEquals(401, app.webhook("pull_request", "h3", body, "sha256=" + "0".repeat(64)).status());
            assertEquals(401, app.webhook("pull_request", "h4", body, WebhookSignature.sign(AppProcess.SECRET, bytes).replace("sha256=", "sha1=")).status());
            // a valid signature of a different body does not authorise this one
            assertEquals(401, app.webhook("pull_request", "h5", body + " ", WebhookSignature.sign(AppProcess.SECRET, bytes)).status());
            assertEquals(0, MySqlSupport.queryLong(db.dataSource(), "SELECT COUNT(*) FROM analysis_run"));
            Response ok = app.webhook("pull_request", "h6", body);
            assertEquals(202, ok.status(), ok.body());
            assertFalse(app.logText().contains(WebhookSignature.sign(AppProcess.SECRET, bytes)), "signatures are not logged");
        }
    }

    @Test
    void pullRequestEventsAreAnalysedOnceAndNoiseIsIgnored() throws Exception {
        MySqlSupport.Database db = MySqlSupport.newDatabase();
        DataSource ds = db.dataSource();
        Path dir = Files.createTempDirectory("ri-pr-");
        try (GitFixture git = new GitFixture(); AppProcess app = AppProcess.start("it-pr", db, git, dir, Map.of())) {
            String opened = git.pullRequestPayload("opened", 3, git.head);
            Response first = app.webhook("pull_request", "pr-opened", opened);
            assertEquals(202, first.status(), first.body());
            assertEquals("ACCEPTED", first.field("status"));
            long run = Long.parseLong(first.field("runId"));
            assertEquals("COMPLETED", app.awaitTerminal(run, 120), app.tail(30));

            // GitHub redelivers the same delivery id, and sends the same commit again under a new id
            assertEquals("DUPLICATE", app.webhook("pull_request", "pr-opened", opened).field("status"));
            Response again = app.webhook("pull_request", "pr-synchronize", git.pullRequestPayload("synchronize", 3, git.head));
            assertEquals("DUPLICATE", again.field("status"), again.body());
            assertEquals(String.valueOf(run), again.field("runId"));
            assertEquals(1, MySqlSupport.queryLong(ds, "SELECT COUNT(*) FROM analysis_run"));

            // events that need no analysis
            assertEquals("IGNORED", app.webhook("pull_request", "pr-closed", git.pullRequestPayload("closed", 3, git.head)).field("status"));
            assertEquals("IGNORED", app.webhook("pull_request", "pr-labeled", git.pullRequestPayload("labeled", 3, git.head)).field("status"));
            assertEquals("IGNORED", app.webhook("ping", "ping-1", "{\"zen\":\"Keep it logically awesome.\"}").field("status"));
            assertEquals("IGNORED", app.webhook("issues", "issues-1", "{\"action\":\"opened\"}").field("status"));
            assertEquals("IGNORED", app.webhook("pull_request", "other-repo", git.pullRequestPayload("opened", 9, git.head)
                    .replace("\"full_name\":\"acme/shop\"}}", "\"full_name\":\"evil/other\"}}")).field("status"));
            assertEquals(1, MySqlSupport.queryLong(ds, "SELECT COUNT(*) FROM analysis_run"), "ignored events create no run");

            // malformed but correctly signed input is a 400, not a crash
            assertEquals(400, app.webhook("pull_request", "bad-json", "{not json").status());
            assertTrue(app.alive());

            // a new commit on the same pull request is a new analysis, over the right commits
            git.pullRef(3, git.head2);
            Response next = app.webhook("pull_request", "pr-sync-2", git.pullRequestPayload("synchronize", 3, git.head2));
            assertEquals("ACCEPTED", next.field("status"), next.body());
            long run2 = Long.parseLong(next.field("runId"));
            assertEquals("COMPLETED", app.awaitTerminal(run2, 120), app.tail(30));
            assertEquals(git.head2, singleString(ds, "SELECT head_sha FROM analysis_run WHERE id = " + run2));
            assertEquals(git.head, singleString(ds, "SELECT head_sha FROM analysis_run WHERE id = " + run), "the first run keeps its own commit");
        }
    }

    @Test
    void aForkPullRequestIsAnalysedButNeverExecuted() throws Exception {
        MySqlSupport.Database db = MySqlSupport.newDatabase();
        DataSource ds = db.dataSource();
        Path dir = Files.createTempDirectory("ri-fork-");
        try (GitFixture git = new GitFixture(); AppProcess app = AppProcess.start("it-fork", db, git, dir, Map.of())) {
            git.pullRef(4, git.head);
            Response r = app.webhook("pull_request", "fork-1",
                    git.pullRequestPayload("opened", 4, git.head, "{\"id\":200,\"full_name\":\"mallory/shop\"}"));
            assertEquals(202, r.status(), r.body());
            String status = app.awaitTerminal(Long.parseLong(r.field("runId")), 120);
            assertNotNull(status);
            assertTrue(status.equals("COMPLETED") || status.equals("FAILED"), "terminal: " + status + "\n" + app.tail(30));
            assertEquals(0, MySqlSupport.queryLong(ds, "SELECT COUNT(*) FROM test_execution_run"), "fork code is never executed");
        }
    }

    private static String singleString(DataSource ds, String sql) throws Exception {
        try (var c = ds.getConnection(); var st = c.createStatement(); var rs = st.executeQuery(sql)) {
            return rs.next() && rs.getString(1) != null ? rs.getString(1) : "";
        }
    }
}
