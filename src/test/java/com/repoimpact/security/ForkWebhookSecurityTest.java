package com.repoimpact.security;

import com.repoimpact.github.ImpactJob;
import com.repoimpact.github.PullRequestSource;
import com.repoimpact.github.SourcePayloads;
import com.repoimpact.github.WebhookEvent;
import com.repoimpact.github.WebhookService;
import com.repoimpact.github.WebhookSignature;
import com.repoimpact.security.SecurityProperties.Account;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemorySourceStore;
import com.repoimpact.web.ApiExceptionHandler;
import com.repoimpact.web.GitHubWebhookController;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Pull request webhooks (same repository and fork) through the real Phase 6 security chain and the real webhook
 * service: the signature is the only credential, and the stored source is whatever the signed payload said.
 */
@SpringJUnitWebConfig(ForkWebhookSecurityTest.Config.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class ForkWebhookSecurityTest {

    private static final String SECRET = "fork-test-secret";

    /** Holds what the (replaced) analysis job was asked to analyse; a holder, because Spring injects List fields as collections of beans. */
    static final class Recorder {
        final List<WebhookEvent> events = Collections.synchronizedList(new ArrayList<>());
    }

    @Configuration
    @EnableWebMvc
    @Import({SecurityConfig.class, ApiExceptionHandler.class})
    static class Config {
        @Bean
        SecurityProperties securityProperties() {
            BCryptPasswordEncoder enc = new BCryptPasswordEncoder(4);
            SecurityProperties p = new SecurityProperties();
            p.setUsers(List.of(new Account("admin", enc.encode("admin-pw"), List.of("ADMIN"), List.of())));
            return p;
        }

        @Bean
        InMemoryAnalysisStore analysisStore() {
            return new InMemoryAnalysisStore();
        }

        @Bean
        InMemorySourceStore sourceStore() {
            return new InMemorySourceStore();
        }

        @Bean
        Recorder recorder() {
            return new Recorder();
        }

        @Bean
        GitHubWebhookController webhookController(InMemoryAnalysisStore runs, InMemorySourceStore sources, Recorder recorder) {
            ImpactJob job = new ImpactJob(null, null) {
                @Override
                public void run(long runId, WebhookEvent event) {
                    recorder.events.add(event);
                }
            };
            return new GitHubWebhookController(new WebhookService(SECRET, Set.of(), runs, job, Runnable::run, sources));
        }
    }

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private InMemoryAnalysisStore runs;
    @Autowired
    private InMemorySourceStore sources;
    @Autowired
    private Recorder recorder;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    private static MockHttpServletRequestBuilder hook(String delivery, String json, String signature) {
        MockHttpServletRequestBuilder b = post("/api/webhooks/github")
                .header("X-GitHub-Event", "pull_request")
                .header("X-GitHub-Delivery", delivery)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.getBytes(StandardCharsets.UTF_8));
        return signature == null ? b : b.header("X-Hub-Signature-256", signature);
    }

    private static String sign(String json) {
        return WebhookSignature.sign(SECRET, json.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void aSignedForkPullRequestIsAnalysedAndRecordedAsAFork() throws Exception {
        String json = SourcePayloads.forkPr("opened", 3);
        mvc.perform(hook("fork-1", json, sign(json)))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(content().string(not(containsString(SECRET))));
        PullRequestSource s = sources.find("fork-1").orElseThrow();
        assertTrue(s.known());
        assertFalse(s.sameRepository());
        assertEquals(1, recorder.events.size(), "forks are analysed");
        assertEquals("acme/shop", recorder.events.get(0).repository());
    }

    @Test
    void aSignedSameRepositoryPullRequestIsRecordedAsSame() throws Exception {
        String json = SourcePayloads.sameRepoPr("synchronize", 3);
        mvc.perform(hook("same-1", json, sign(json))).andExpect(status().isAccepted());
        assertTrue(sources.find("same-1").orElseThrow().sameRepository());
    }

    @Test
    void anUnsignedOrBadlySignedPullRequestChangesNothing() throws Exception {
        String json = SourcePayloads.sameRepoPr("opened", 3);
        mvc.perform(hook("bad-1", json, null)).andExpect(status().isUnauthorized());
        mvc.perform(hook("bad-2", json, "sha256=" + "0".repeat(64))).andExpect(status().isUnauthorized());
        assertTrue(sources.find("bad-1").isEmpty());
        assertTrue(sources.find("bad-2").isEmpty());
        assertTrue(runs.recent(null, 10).isEmpty());
        assertTrue(recorder.events.isEmpty());
    }

    @Test
    void aSignedBodyThatWasTamperedWithIsRefusedSoASourceCannotBeForged() throws Exception {
        String forkJson = SourcePayloads.forkPr("opened", 3);
        String forged = SourcePayloads.sameRepoPr("opened", 3);
        mvc.perform(hook("forged-1", forged, sign(forkJson))).andExpect(status().isUnauthorized());
        assertTrue(sources.find("forged-1").isEmpty());
        assertTrue(runs.recent(null, 10).isEmpty());
    }
}
