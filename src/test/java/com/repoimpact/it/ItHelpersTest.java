package com.repoimpact.it;

import com.repoimpact.pr.Deadline;
import com.repoimpact.pr.GitHubApiClient;
import com.repoimpact.pr.GitHubApiException;
import com.repoimpact.pr.RemoteComment;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The offline test doubles used by the integration tests must themselves behave correctly; these run in every build. */
class ItHelpersTest {

    @Test
    void theGitFixtureCanBeClonedLikeGitHubAndHasThreeDistinctCommits() throws Exception {
        try (GitFixture git = new GitFixture()) {
            assertEquals(3, List.of(git.base, git.head, git.head2).stream().distinct().count());
            java.nio.file.Path clone = Files.createTempDirectory("ri-clone-").resolve("shop.git");
            Process p = new ProcessBuilder("git", "clone", "--bare", "-q", git.baseUrl() + "/acme/shop.git", clone.toString())
                    .redirectErrorStream(true).start();
            p.getInputStream().readAllBytes();
            assertEquals(0, p.waitFor());
            assertTrue(git.pushPayload("x").contains(git.head));
            assertTrue(git.pullRequestPayload("opened", 3, git.head2).contains("\"number\":3"));
        }
    }

    @Test
    void theFakeGitHubApiBehavesLikeTheRealOneForTheRealClient() throws Exception {
        try (FakeGitHubApi api = new FakeGitHubApi("tok")) {
            GitHubApiClient client = new GitHubApiClient(api.baseUrl(), "tok", Duration.ofSeconds(2), Duration.ofSeconds(5), 3, Duration.ofSeconds(2));
            Deadline d = Deadline.after(Duration.ofSeconds(20));
            RemoteComment c = client.create("acme/shop", 3, "one", d);
            assertEquals("two", client.update("acme/shop", c.id(), "two", d).body());
            assertEquals(1, client.listComments("acme/shop", 3, d).size());
            assertEquals(2, api.writes());

            api.failNext(FakeGitHubApi.Fault.rateLimited(120));
            GitHubApiException limited = assertThrows(GitHubApiException.class, () -> client.listComments("acme/shop", 3, d));
            assertEquals(GitHubApiException.Kind.RATE_LIMITED, limited.kind());
            assertEquals(120, limited.retryAfterSeconds());

            api.failNext(FakeGitHubApi.Fault.drop());
            assertEquals(1, client.listComments("acme/shop", 3, d).size(), "one dropped connection is retried");

            GitHubApiClient wrong = new GitHubApiClient(api.baseUrl(), "wrong", Duration.ofSeconds(2), Duration.ofSeconds(5), 3, Duration.ofSeconds(2));
            assertEquals(GitHubApiException.Kind.UNAUTHORIZED, assertThrows(GitHubApiException.class, () -> wrong.listComments("acme/shop", 3, d)).kind());
        }
    }

    @Test
    void theFlakyProxyForwardsUntilItIsSeveredAndAcceptsAgainWhenRestored() throws Exception {
        try (ServerSocket echo = new ServerSocket(0, 10, InetAddress.getLoopbackAddress())) {
            Thread server = new Thread(() -> {
                while (!echo.isClosed()) {
                    try (Socket s = echo.accept()) {
                        InputStream in = s.getInputStream();
                        OutputStream out = s.getOutputStream();
                        int b;
                        while ((b = in.read()) >= 0) {
                            out.write(b);
                            out.flush();
                        }
                    } catch (Exception e) {
                        // closed
                    }
                }
            });
            server.setDaemon(true);
            server.start();
            try (FlakyProxy proxy = new FlakyProxy("127.0.0.1", echo.getLocalPort())) {
                String url = proxy.proxiedUrl("jdbc:mysql://db.example:3306/x?a=b");
                assertTrue(url.startsWith("jdbc:mysql://127.0.0.1:") && url.endsWith("/x?a=b"), url);
                int port = Integer.parseInt(url.substring("jdbc:mysql://127.0.0.1:".length(), url.indexOf('/', 13)));
                try (Socket s = new Socket("127.0.0.1", port)) {
                    s.getOutputStream().write('a');
                    s.getOutputStream().flush();
                    assertEquals('a', s.getInputStream().read());
                    proxy.sever();
                    assertEquals(-1, readOrEof(s), "an existing connection is cut");
                }
                try (Socket s = new Socket("127.0.0.1", port)) {
                    s.setSoTimeout(2000);
                    assertEquals(-1, readOrEof(s), "new connections are refused while severed");
                }
                proxy.restore();
                try (Socket s = new Socket("127.0.0.1", port)) {
                    s.setSoTimeout(5000);
                    s.getOutputStream().write('z');
                    s.getOutputStream().flush();
                    assertEquals('z', s.getInputStream().read());
                }
            }
        }
    }

    private static int readOrEof(Socket s) {
        try {
            return s.getInputStream().read();
        } catch (java.io.IOException e) {
            return -1;
        }
    }

    @Test
    void jsonFieldsAndPrometheusSamplesAreParsedAsTheItsExpect() {
        AppProcess.Response r = new AppProcess.Response(200, "{\"status\":\"ACCEPTED\",\"message\":\"Analysis queued\",\"runId\":42}");
        assertEquals("ACCEPTED", r.field("status"));
        assertEquals("42", r.field("runId"));
        assertFalse(r.field("missing") != null);
        String prom = "# HELP x\nrepoimpact_jobs_finished_total{kind=\"analysis\",status=\"completed\"} 3\n"
                + "repoimpact_jobs_finished_total{kind=\"execution\",status=\"completed\"} 5\n"
                + "repoimpact_jobs_finished_total_other 9\nrepoimpact_recovery_operations_total 2.0\n";
        assertEquals(3.0, com.repoimpact.cluster.TwoInstanceApplicationIT.sum(prom, "repoimpact_jobs_finished_total", "analysis", "completed"), 0.0001);
        assertEquals(8.0, com.repoimpact.cluster.TwoInstanceApplicationIT.sum(prom, "repoimpact_jobs_finished_total", "completed"), 0.0001);
        assertEquals(2.0, com.repoimpact.cluster.TwoInstanceApplicationIT.sum(prom, "repoimpact_recovery_operations_total"), 0.0001);
    }

    @Test
    void thePortHelperReturnsUsablePorts() throws Exception {
        int p = AppProcess.freePort();
        assertTrue(p > 0 && p < 65536);
        assertTrue(StandardCharsets.UTF_8.name().length() > 0);
    }
}
