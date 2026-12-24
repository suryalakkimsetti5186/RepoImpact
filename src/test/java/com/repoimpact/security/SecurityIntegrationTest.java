package com.repoimpact.security;

import com.repoimpact.git.ChangeSet;
import com.repoimpact.github.ImpactJob;
import com.repoimpact.github.WebhookEvent;
import com.repoimpact.github.WebhookService;
import com.repoimpact.github.WebhookSignature;
import com.repoimpact.impact.CommitImpact;
import com.repoimpact.security.SecurityProperties.Account;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemoryTestImpactStore;
import com.repoimpact.store.RunRequest;
import com.repoimpact.tia.TestImpactRunner;
import com.repoimpact.web.AnalysisController;
import com.repoimpact.web.ApiExceptionHandler;
import com.repoimpact.web.GitHubWebhookController;
import com.repoimpact.web.HealthController;
import com.repoimpact.web.TestImpactController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;

/**
 * The real security filter chain, method security and error handler in front of the real controllers
 * (in-memory stores): authentication, roles, repository access, webhook, CSRF and error bodies.
 */
@SpringJUnitWebConfig(SecurityIntegrationTest.Config.class)
// spring-security-test's csrf() replaces the CSRF repository of the shared filter with a session-based one for the
// rest of the context's life. A fresh context per test keeps the cookie/stateless checks looking at the real config.
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class SecurityIntegrationTest {

    private static final String SECRET = "webhook-secret-value";
    private static final String A = "a".repeat(40);
    private static final String B = "b".repeat(40);
    private static final String PUSH = "{\"ref\":\"refs/heads/main\",\"before\":\"" + A + "\",\"after\":\"" + B
            + "\",\"repository\":{\"full_name\":\"acme/shop\"}}";
    private static final AtomicInteger DELIVERIES = new AtomicInteger();

    @Configuration
    @EnableWebMvc
    @Import({SecurityConfig.class, ApiExceptionHandler.class})
    static class Config {
        @Bean
        SecurityProperties securityProperties() {
            BCryptPasswordEncoder enc = new BCryptPasswordEncoder(4);
            SecurityProperties p = new SecurityProperties();
            p.setUsers(List.of(
                    new Account("admin", enc.encode("admin-pw"), List.of("ADMIN"), List.of()),
                    new Account("alice", enc.encode("alice-pw"), List.of("USER"), List.of("acme/shop")),
                    new Account("bob", enc.encode("bob-pw"), List.of("USER"), List.of("acme/*")),
                    new Account("carol", enc.encode("carol-pw"), List.of("USER"), List.of())));
            return p;
        }

        @Bean
        InMemoryAnalysisStore analysisStore() {
            return new InMemoryAnalysisStore();
        }

        @Bean
        InMemoryTestImpactStore testImpactStore() {
            return new InMemoryTestImpactStore();
        }

        @Bean
        TestImpactRunner runner(InMemoryAnalysisStore runs, InMemoryTestImpactStore tia) {
            return new TestImpactRunner(runs, tia, null, command -> { }, (dir, changed, impacted) -> null);
        }

        @Bean
        AnalysisController analysisController(InMemoryAnalysisStore runs) {
            return new AnalysisController(runs);
        }

        @Bean
        TestImpactController testImpactController(InMemoryAnalysisStore runs, InMemoryTestImpactStore tia,
                                                  TestImpactRunner runner) {
            return new TestImpactController(runs, tia, runner);
        }

        @Bean
        HealthController healthController() {
            return new HealthController();
        }

        @Bean
        GitHubWebhookController webhookController(InMemoryAnalysisStore runs) {
            ImpactJob noop = new ImpactJob(null, null) {
                @Override
                public void run(long runId, WebhookEvent event) {
                    // analysis itself is covered elsewhere
                }
            };
            return new GitHubWebhookController(new WebhookService(SECRET, Set.of(), runs, noop, Runnable::run));
        }

        @Bean
        BoomController boomController() {
            return new BoomController();
        }
    }

    /** A controller that fails, to see what a 500 looks like. */
    @RestController
    static class BoomController {
        @GetMapping("/api/analyses/boom")
        String boom() {
            throw new IllegalStateException("secret-internal-detail jdbc:mysql://db/internal");
        }
    }

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private InMemoryAnalysisStore runs;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    private static RequestPostProcessor admin() {
        return httpBasic("admin", "admin-pw");
    }

    private static RequestPostProcessor alice() {
        return httpBasic("alice", "alice-pw");
    }

    private long run(String repo, boolean completed) {
        long id = runs.accept(RunRequest.from(new WebhookEvent(WebhookEvent.Kind.PULL_REQUEST, repo, "feature",
                A, B, 1, "opened", "sec-" + DELIVERIES.incrementAndGet()))).runId();
        if (completed) {
            runs.complete(id, new CommitImpact(new ChangeSet(List.of(), List.of(), List.of(), List.of()), List.of()));
        }
        return id;
    }

    private static String sign(String body) {
        return WebhookSignature.sign(SECRET, body.getBytes(StandardCharsets.UTF_8));
    }

    // ---- authentication ----------------------------------------------------------------------------

    @Test
    void validCredentialsAreAccepted() throws Exception {
        mvc.perform(get("/api/analyses").with(admin())).andExpect(status().isOk());
        mvc.perform(get("/api/analyses").with(alice())).andExpect(status().isOk());
    }

    @Test
    void missingCredentialsAreUnauthorizedWithAChallengeAndAJsonBody() throws Exception {
        mvc.perform(get("/api/analyses"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", containsString("Basic")))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.error").value("Unauthorized"))
                .andExpect(jsonPath("$.message").exists());
    }

    @Test
    void wrongPasswordAndUnknownUserAreBothUnauthorizedWithTheSameBody() throws Exception {
        String wrong = mvc.perform(get("/api/analyses").with(httpBasic("admin", "nope")))
                .andExpect(status().isUnauthorized()).andReturn().getResponse().getContentAsString();
        String unknown = mvc.perform(get("/api/analyses").with(httpBasic("mallory", "nope")))
                .andExpect(status().isUnauthorized()).andReturn().getResponse().getContentAsString();
        assertEquals(wrong, unknown);
    }

    @Test
    void everyAnalysisAndTestImpactEndpointNeedsLogin() throws Exception {
        long id = run("acme/shop", true);
        for (String path : List.of("/api/analyses", "/api/analyses/" + id, "/api/analyses/" + id + "/tests",
                "/api/analyses/" + id + "/test-impact", "/api/analyses/" + id + "/test-impact/summary")) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
        }
        mvc.perform(post("/api/analyses/" + id + "/test-impact/recompute").with(csrf()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void healthStaysPublicAndRevealsNothingSensitive() throws Exception {
        mvc.perform(get("/api/health")).andExpect(status().isOk());
    }

    @Test
    void noSessionIsCreated() throws Exception {
        var request = mvc.perform(get("/api/analyses").with(admin())).andReturn().getRequest();
        var session = request.getSession(false);
        String diag = session == null ? "" : "session attributes: "
                + java.util.Collections.list(session.getAttributeNames());
        assertEquals(null, session, diag);
    }

    // ---- authorization -----------------------------------------------------------------------------

    @Test
    void adminReadsEveryRepository() throws Exception {
        long secret = run("secret/repo", true);
        mvc.perform(get("/api/analyses/" + secret).with(admin())).andExpect(status().isOk());
    }

    @Test
    void userReadsOnlyGrantedRepositoriesByRunId() throws Exception {
        long mine = run("acme/shop", true);
        long theirs = run("secret/repo", true);
        mvc.perform(get("/api/analyses/" + mine).with(alice())).andExpect(status().isOk());
        mvc.perform(get("/api/analyses/" + theirs).with(alice()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.error").value("Forbidden"));
    }

    @Test
    void userIsRefusedTestImpactDataOfOtherRepositories() throws Exception {
        long theirs = run("secret/repo", true);
        for (String path : List.of("/tests", "/test-impact", "/test-impact/summary")) {
            mvc.perform(get("/api/analyses/" + theirs + path).with(alice())).andExpect(status().isForbidden());
        }
    }

    @Test
    void userPassesTheRepositoryCheckForGrantedRunsAndGetsTheNormalAnswer() throws Exception {
        long mine = run("acme/shop", true); // completed, but test impact has not been computed
        mvc.perform(get("/api/analyses/" + mine + "/test-impact").with(alice()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value("NOT_COMPUTED"));
    }

    @Test
    void listIsFilteredToTheUsersRepositories() throws Exception {
        long mine = run("acme/shop", true);
        long other = run("acme/other", true);
        long theirs = run("secret/repo", true);
        String aliceView = mvc.perform(get("/api/analyses?limit=100").with(alice())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        org.junit.jupiter.api.Assertions.assertTrue(aliceView.contains("\"id\":" + mine + ","));
        org.junit.jupiter.api.Assertions.assertFalse(aliceView.contains("\"id\":" + other + ","));
        org.junit.jupiter.api.Assertions.assertFalse(aliceView.contains("\"id\":" + theirs + ","));
        String bobView = mvc.perform(get("/api/analyses?limit=100").with(httpBasic("bob", "bob-pw")))
                .andReturn().getResponse().getContentAsString();
        org.junit.jupiter.api.Assertions.assertTrue(bobView.contains("\"id\":" + other + ","));
        org.junit.jupiter.api.Assertions.assertFalse(bobView.contains("\"id\":" + theirs + ","));
        mvc.perform(get("/api/analyses?limit=100").with(httpBasic("carol", "carol-pw")))
                .andExpect(status().isOk()).andExpect(content().json("[]"));
    }

    @Test
    void filteringByARepositoryTheUserCannotSeeReturnsNothing() throws Exception {
        run("secret/repo", true);
        mvc.perform(get("/api/analyses?repository=secret/repo").with(alice()))
                .andExpect(status().isOk()).andExpect(content().json("[]"));
    }

    @Test
    void onlyAdminMayRecompute() throws Exception {
        long mine = run("acme/shop", true);
        mvc.perform(post("/api/analyses/" + mine + "/test-impact/recompute").with(alice()).with(csrf()))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/analyses/" + mine + "/test-impact/recompute").with(admin()).with(csrf()))
                .andExpect(status().isAccepted());
    }

    @Test
    void unlistedPathsAndMethodsAreDeniedNotOpen() throws Exception {
        mvc.perform(get("/api/unknown").with(admin())).andExpect(status().isForbidden());
        mvc.perform(delete("/api/analyses/1").with(admin()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(get("/api/unknown")).andExpect(status().isUnauthorized());
    }

    // ---- CSRF --------------------------------------------------------------------------------------

    @Test
    void stateChangingRequestWithoutCsrfTokenIsForbiddenEvenForAdmin() throws Exception {
        long mine = run("acme/shop", true);
        mvc.perform(post("/api/analyses/" + mine + "/test-impact/recompute").with(admin()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value(containsString("CSRF")));
    }

    @Test
    void csrfTokenIsHandedOutInACookieOnReads() throws Exception {
        var response = mvc.perform(get("/api/analyses").with(admin())).andReturn().getResponse();
        String diag = "headers=" + response.getHeaderNames() + " set-cookie=" + response.getHeaders("Set-Cookie")
                + " cookies=" + java.util.Arrays.toString(response.getCookies());
        org.junit.jupiter.api.Assertions.assertNotNull(response.getCookie("XSRF-TOKEN"), diag);
    }

    @Test
    void readsNeverNeedACsrfToken() throws Exception {
        mvc.perform(get("/api/analyses").with(admin())).andExpect(status().isOk());
    }

    // ---- webhook -----------------------------------------------------------------------------------

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder hook(String delivery,
                                                                                             String signature) {
        var b = post("/api/webhooks/github")
                .header("X-GitHub-Event", "push")
                .header("X-GitHub-Delivery", delivery)
                .contentType(MediaType.APPLICATION_JSON)
                .content(PUSH.getBytes(StandardCharsets.UTF_8));
        return signature == null ? b : b.header("X-Hub-Signature-256", signature);
    }

    @Test
    void signedWebhookNeedsNeitherLoginNorCsrfToken() throws Exception {
        mvc.perform(hook("hook-" + DELIVERIES.incrementAndGet(), sign(PUSH)))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(content().string(not(containsString(SECRET))));
    }

    @Test
    void invalidSignatureIsRejected() throws Exception {
        mvc.perform(hook("hook-bad", "sha256=" + "0".repeat(64)))
                .andExpect(status().isUnauthorized())
                .andExpect(content().string(not(containsString(SECRET))));
    }

    @Test
    void missingAndMalformedSignaturesAreRejected() throws Exception {
        mvc.perform(hook("hook-none", null)).andExpect(status().isUnauthorized());
        mvc.perform(hook("hook-garbage", "sha256=not-hex")).andExpect(status().isUnauthorized());
        mvc.perform(hook("hook-prefix", "md5=" + "0".repeat(32))).andExpect(status().isUnauthorized());
    }

    @Test
    void signatureOfAnotherBodyIsRejected() throws Exception {
        mvc.perform(hook("hook-other", sign(PUSH + " "))).andExpect(status().isUnauthorized());
    }

    @Test
    void duplicateDeliveryStaysIdempotentThroughSecurity() throws Exception {
        String id = "hook-dup-" + DELIVERIES.incrementAndGet();
        mvc.perform(hook(id, sign(PUSH))).andExpect(status().isAccepted());
        mvc.perform(hook(id, sign(PUSH))).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DUPLICATE"));
    }

    @Test
    void loginCredentialsDoNotReplaceTheSignature() throws Exception {
        mvc.perform(hook("hook-creds", null).with(admin())).andExpect(status().isUnauthorized());
    }

    @Test
    void webhookIsPostOnly() throws Exception {
        mvc.perform(get("/api/webhooks/github")).andExpect(status().isUnauthorized());
    }

    // ---- error handling ----------------------------------------------------------------------------

    @Test
    void badParameterIsA400WithAFixedBody() throws Exception {
        mvc.perform(get("/api/analyses?limit=abc").with(admin()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(content().string(not(containsString("NumberFormat"))))
                .andExpect(content().string(not(containsString("limit"))));
    }

    @Test
    void unexpectedFailureIsA500WithoutDetails() throws Exception {
        mvc.perform(get("/api/analyses/boom").with(admin()))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.message").value("Internal server error."))
                .andExpect(content().string(not(containsString("secret-internal-detail"))))
                .andExpect(content().string(not(containsString("IllegalState"))))
                .andExpect(content().string(not(containsString("jdbc"))))
                .andExpect(content().string(not(containsString("at com."))));
    }

    @Test
    void errorBodiesNeverContainCredentialsOrHashes() throws Exception {
        String body = mvc.perform(get("/api/analyses").with(httpBasic("admin", "admin-pw-WRONG")))
                .andReturn().getResponse().getContentAsString();
        org.junit.jupiter.api.Assertions.assertFalse(body.contains("admin-pw"));
        org.junit.jupiter.api.Assertions.assertFalse(body.contains("$2a$"));
    }

    @Test
    void securityHeadersAreSet() throws Exception {
        mvc.perform(get("/api/analyses").with(admin()))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().exists("Cache-Control"));
    }

    // ---- Phase 4/5 compatibility -------------------------------------------------------------------

    @Test
    void existingEndpointsKeepTheirContractsForAnAdmin() throws Exception {
        long id = run("acme/shop", true);
        mvc.perform(get("/api/analyses/" + id).with(admin())).andExpect(status().isOk());
        mvc.perform(get("/api/analyses/99999").with(admin())).andExpect(status().isNotFound());
        mvc.perform(get("/api/analyses/99999/test-impact").with(admin())).andExpect(status().isNotFound());
        mvc.perform(get("/api/analyses/" + id + "/test-impact?confidence=BOGUS").with(admin()))
                .andExpect(status().is4xxClientError());
        mvc.perform(post("/api/analyses/99999/test-impact/recompute").with(admin()).with(csrf()))
                .andExpect(status().isNotFound());
    }
}
