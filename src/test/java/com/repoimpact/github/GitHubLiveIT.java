package com.repoimpact.github;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.repoimpact.it.ItEnvironment;
import com.repoimpact.pr.Deadline;
import com.repoimpact.pr.GitHubApiClient;
import com.repoimpact.pr.GitHubApiException;
import com.repoimpact.pr.PrCommentRenderer;
import com.repoimpact.pr.RemoteComment;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Live tests against real GitHub, on a DEDICATED test repository with a fine-grained token that you supply:
 *
 * <pre>
 *   REPOIMPACT_IT_GITHUB_TOKEN   fine-grained PAT limited to that one repository: Contents RW, Pull requests RW, Metadata R
 *   REPOIMPACT_IT_GITHUB_REPO    owner/name of the dedicated test repository (default branch must exist)
 *
 *   for the full webhook round trip, an instance of RepoImpact that GitHub can reach (public HTTPS URL) and that this
 *   repository's webhook points at, with REPOIMPACT_AUTO_COMMENT=true, REPOIMPACT_COMMENTS_ENABLED=true and
 *   REPOIMPACT_ALLOWED_REPOS=owner/name:
 *   REPOIMPACT_IT_LIVE_INSTANCE_URL   https://your-host
 *   REPOIMPACT_IT_LIVE_ADMIN_USER / REPOIMPACT_IT_LIVE_ADMIN_PASSWORD   an ADMIN login of that instance
 * </pre>
 *
 * Without the variables these tests are SKIPPED with a printed reason (they are never counted as passed). The token is
 * only ever sent to api.github.com in an Authorization header; it is never logged, printed or written to a file.
 * Every test creates its own branch and pull request and closes/deletes them again in a finally block.
 */
class GitHubLiveIT {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private static final String API = "https://api.github.com";

    private static String env(String name) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? null : v.trim();
    }

    /** A scratch pull request on the test repository. */
    private static final class Scratch implements AutoCloseable {
        final String repo = env("REPOIMPACT_IT_GITHUB_REPO");
        final String token = env("REPOIMPACT_IT_GITHUB_TOKEN");
        final String branch = "ri-it-" + UUID.randomUUID().toString().substring(0, 8);
        String base;
        String fileSha;
        String headSha;
        int number;

        JsonNode call(String method, String path, String body) throws Exception {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(API + path)).timeout(Duration.ofSeconds(30))
                    .header("Authorization", "Bearer " + token).header("Accept", "application/vnd.github+json")
                    .header("X-GitHub-Api-Version", "2022-11-28").header("User-Agent", "RepoImpact-IT");
            if (body == null) {
                b.method(method, HttpRequest.BodyPublishers.noBody());
            } else {
                b.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(body));
            }
            HttpResponse<String> r = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() >= 300) {
                throw new AssertionError("GitHub answered " + r.statusCode() + " for " + method + " " + path);
            }
            return r.body().isBlank() ? JSON.createObjectNode() : JSON.readTree(r.body());
        }

        void open() throws Exception {
            String defaultBranch = call("GET", "/repos/" + repo, null).path("default_branch").asText();
            base = call("GET", "/repos/" + repo + "/git/ref/heads/" + defaultBranch, null).path("object").path("sha").asText();
            call("POST", "/repos/" + repo + "/git/refs", JSON.writeValueAsString(java.util.Map.of("ref", "refs/heads/" + branch, "sha", base)));
            commit("return 1;");
            number = call("POST", "/repos/" + repo + "/pulls", JSON.writeValueAsString(java.util.Map.of(
                    "title", "RepoImpact integration test " + branch, "head", branch, "base", defaultBranch,
                    "body", "Created by the RepoImpact integration tests; closed automatically."))).path("number").asInt();
        }

        /** Writes a Java file on the branch (a new commit each time) and returns the commit sha. */
        String commit(String returnStatement) throws Exception {
            String path = "ri-it/Probe" + branch.replace("-", "") + ".java";
            String source = "package riit;\n\npublic class Probe" + branch.replace("-", "") + " {\n    public int value() {\n        "
                    + returnStatement + "\n    }\n}\n";
            java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
            body.put("message", "integration test commit");
            body.put("content", Base64.getEncoder().encodeToString(source.getBytes(StandardCharsets.UTF_8)));
            body.put("branch", branch);
            if (fileSha != null) {
                body.put("sha", fileSha);
            }
            JsonNode r = call("PUT", "/repos/" + repo + "/contents/" + path, JSON.writeValueAsString(body));
            fileSha = r.path("content").path("sha").asText();
            headSha = r.path("commit").path("sha").asText();
            return headSha;
        }

        @Override
        public void close() {
            try {
                if (number > 0) {
                    call("PATCH", "/repos/" + repo + "/pulls/" + number, "{\"state\":\"closed\"}");
                }
            } catch (Exception e) {
                System.err.println("[IT-CLEANUP] could not close pull request #" + number + " in " + repo);
            }
            try {
                call("DELETE", "/repos/" + repo + "/git/refs/heads/" + branch, null);
            } catch (Exception e) {
                System.err.println("[IT-CLEANUP] could not delete branch " + branch + " in " + repo);
            }
        }
    }

    private static void requireLive() {
        ItEnvironment.optional(env("REPOIMPACT_IT_GITHUB_TOKEN") != null && env("REPOIMPACT_IT_GITHUB_REPO") != null,
                "live GitHub test skipped: set REPOIMPACT_IT_GITHUB_TOKEN and REPOIMPACT_IT_GITHUB_REPO (a dedicated test repository)");
    }

    @Test
    void theRealClientCreatesFindsAndEditsACommentOnARealPullRequest() throws Exception {
        requireLive();
        try (Scratch pr = new Scratch()) {
            pr.open();
            GitHubApiClient client = new GitHubApiClient(API, pr.token, Duration.ofSeconds(10), Duration.ofSeconds(20), 3, Duration.ofSeconds(10));
            Deadline d = Deadline.after(Duration.ofSeconds(60));
            RemoteComment created = client.create(pr.repo, pr.number, PrCommentRenderer.MARKER + "\nintegration test v1", d);
            assertTrue(created.id() > 0);
            List<RemoteComment> listed = client.listComments(pr.repo, pr.number, d);
            assertTrue(listed.stream().anyMatch(c -> c.id() == created.id()));
            RemoteComment edited = client.update(pr.repo, created.id(), PrCommentRenderer.MARKER + "\nintegration test v2", d);
            assertEquals(created.id(), edited.id(), "editing keeps the same comment");
            assertEquals(1, client.listComments(pr.repo, pr.number, d).stream().filter(c -> c.body().contains("integration test v")).count());
        }
    }

    @Test
    void aWrongTokenIsRejectedAsUnauthorizedAndTheTokenIsNotInTheError() throws Exception {
        requireLive();
        String bad = "ghp_" + "x".repeat(36);
        GitHubApiClient client = new GitHubApiClient(API, bad, Duration.ofSeconds(10), Duration.ofSeconds(20), 2, Duration.ofSeconds(5));
        GitHubApiException e = org.junit.jupiter.api.Assertions.assertThrows(GitHubApiException.class,
                () -> client.listComments(env("REPOIMPACT_IT_GITHUB_REPO"), 1, Deadline.after(Duration.ofSeconds(30))));
        assertEquals(GitHubApiException.Kind.UNAUTHORIZED, e.kind());
        assertFalse(String.valueOf(e.getMessage()).contains(bad));
    }

    @Test
    void aRealWebhookRoundTripAnalysesThePullRequestAndMaintainsOneComment() throws Exception {
        requireLive();
        String instance = env("REPOIMPACT_IT_LIVE_INSTANCE_URL");
        String user = env("REPOIMPACT_IT_LIVE_ADMIN_USER");
        String password = env("REPOIMPACT_IT_LIVE_ADMIN_PASSWORD");
        ItEnvironment.optional(instance != null && user != null && password != null,
                "live webhook round trip skipped: set REPOIMPACT_IT_LIVE_INSTANCE_URL, REPOIMPACT_IT_LIVE_ADMIN_USER and REPOIMPACT_IT_LIVE_ADMIN_PASSWORD "
                        + "(a publicly reachable RepoImpact whose webhook is configured on the test repository)");
        String basic = "Basic " + Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
        try (Scratch pr = new Scratch()) {
            pr.open();
            String first = pr.headSha;
            awaitAnalysis(instance, basic, pr.repo, first);
            RemoteComment c1 = awaitComment(pr, null);
            String second = pr.commit("return 2;");
            awaitAnalysis(instance, basic, pr.repo, second);
            RemoteComment c2 = awaitComment(pr, c1);
            assertEquals(c1.id(), c2.id(), "the same comment is edited, never duplicated");
            assertEquals(1, new GitHubApiClient(API, pr.token, Duration.ofSeconds(10), Duration.ofSeconds(20), 3, Duration.ofSeconds(10))
                    .listComments(pr.repo, pr.number, Deadline.after(Duration.ofSeconds(60))).stream()
                    .filter(c -> c.body().startsWith(PrCommentRenderer.MARKER)).count());
        }
    }

    private static void awaitAnalysis(String instance, String basic, String repo, String sha) throws Exception {
        long end = System.nanoTime() + 300_000_000_000L;
        String last = "no analysis seen";
        while (System.nanoTime() < end) {
            HttpResponse<String> r = HTTP.send(HttpRequest.newBuilder(URI.create(instance.replaceAll("/+$", "") + "/api/analyses?repository=" + repo + "&limit=50"))
                    .header("Authorization", basic).timeout(Duration.ofSeconds(20)).GET().build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() == 200) {
                for (JsonNode run : JSON.readTree(r.body())) {
                    if (sha.equals(run.path("headSha").asText())) {
                        last = run.path("status").asText();
                        if (last.equals("COMPLETED")) {
                            return;
                        }
                        assertFalse(last.equals("FAILED") || last.equals("INTERRUPTED"), "the analysis ended as " + last);
                    }
                }
            }
            Thread.sleep(3000);
        }
        throw new AssertionError("the instance did not complete an analysis of " + sha + " in 5 minutes (last status: " + last
                + "); check the webhook delivery in the repository settings");
    }

    private static RemoteComment awaitComment(Scratch pr, RemoteComment previous) throws Exception {
        GitHubApiClient client = new GitHubApiClient(API, pr.token, Duration.ofSeconds(10), Duration.ofSeconds(20), 3, Duration.ofSeconds(10));
        long end = System.nanoTime() + 300_000_000_000L;
        while (System.nanoTime() < end) {
            for (RemoteComment c : client.listComments(pr.repo, pr.number, Deadline.after(Duration.ofSeconds(60)))) {
                if (c.body().startsWith(PrCommentRenderer.MARKER) && (previous == null || !c.body().equals(previous.body()))) {
                    return c;
                }
            }
            Thread.sleep(3000);
        }
        throw new AssertionError("no RepoImpact comment (or no new version of it) appeared within 5 minutes");
    }
}
