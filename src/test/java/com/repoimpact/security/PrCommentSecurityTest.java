package com.repoimpact.security;

import com.repoimpact.exec.ExecutionFixtures;
import com.repoimpact.exec.Redactor;
import com.repoimpact.pr.Deadline;
import com.repoimpact.pr.GitHubApiException;
import com.repoimpact.pr.InMemoryPrCommentStore;
import com.repoimpact.pr.PrCommentRenderer;
import com.repoimpact.pr.PrCommentService;
import com.repoimpact.pr.PullRequestCommentApi;
import com.repoimpact.pr.RemoteComment;
import com.repoimpact.security.SecurityProperties.Account;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemoryTestExecutionStore;
import com.repoimpact.store.InMemoryTestImpactStore;
import com.repoimpact.web.ApiExceptionHandler;
import com.repoimpact.web.PrCommentController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The real security chain (Phase 6) in front of the Phase 7.3 comment endpoints. The GitHub side is a recording fake:
 * a refused request must never reach it.
 */
@SpringJUnitWebConfig(PrCommentSecurityTest.Config.class)
// csrf() swaps the CSRF repository of the shared filter for the rest of the context's life (see SecurityIntegrationTest)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class PrCommentSecurityTest {

    private static final AtomicInteger DELIVERIES = new AtomicInteger();

    static final class RecordingApi implements PullRequestCommentApi {
        final List<String> calls = Collections.synchronizedList(new ArrayList<>());

        @Override
        public List<RemoteComment> listComments(String repository, int prNumber, Deadline deadline) throws GitHubApiException {
            calls.add("list");
            return List.of();
        }

        @Override
        public RemoteComment create(String repository, int prNumber, String body, Deadline deadline) throws GitHubApiException {
            calls.add("create");
            return new RemoteComment(1, body, "https://example.test/c/1");
        }

        @Override
        public RemoteComment update(String repository, long commentId, String body, Deadline deadline) throws GitHubApiException {
            calls.add("update");
            return new RemoteComment(commentId, body, "https://example.test/c/" + commentId);
        }
    }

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
        InMemoryTestExecutionStore testExecutionStore() {
            return new InMemoryTestExecutionStore();
        }

        @Bean
        RecordingApi recordingApi() {
            return new RecordingApi();
        }

        @Bean
        PrCommentService prCommentService(InMemoryAnalysisStore runs, InMemoryTestImpactStore tia,
                                          InMemoryTestExecutionStore executions, RecordingApi api) {
            return new PrCommentService(runs, tia, executions, new InMemoryPrCommentStore(), api, new PrCommentRenderer(),
                    new Redactor(), true, Duration.ofSeconds(20), Clock.systemUTC());
        }

        @Bean
        PrCommentController prCommentController(PrCommentService service) {
            return new PrCommentController(service);
        }
    }

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private InMemoryAnalysisStore runs;
    @Autowired
    private InMemoryTestImpactStore tia;
    @Autowired
    private RecordingApi api;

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

    private static RequestPostProcessor carol() {
        return httpBasic("carol", "carol-pw");
    }

    private long analysis(String repository) {
        return ExecutionFixtures.completedAnalysis(runs, tia, repository, "sec73-" + DELIVERIES.incrementAndGet());
    }

    @Test
    void bothEndpointsNeedLogin() throws Exception {
        long id = analysis("acme/shop");
        mvc.perform(get("/api/analyses/" + id + "/pr-comment")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/analyses/" + id + "/pr-comment").with(csrf())).andExpect(status().isUnauthorized());
        assertTrue(api.calls.isEmpty());
    }

    @Test
    void onlyAnAdminMayPublish() throws Exception {
        long id = analysis("acme/shop");
        mvc.perform(post("/api/analyses/" + id + "/pr-comment").with(alice()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post("/api/analyses/" + id + "/pr-comment").with(carol()).with(csrf())).andExpect(status().isForbidden());
        assertTrue(api.calls.isEmpty(), "a refused request never reaches GitHub");
        mvc.perform(post("/api/analyses/" + id + "/pr-comment").with(admin()).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("POSTED"));
        assertEquals(List.of("list", "create"), api.calls);
    }

    @Test
    void aPublishWithoutACsrfTokenIsForbiddenEvenForAnAdmin() throws Exception {
        long id = analysis("acme/shop");
        mvc.perform(post("/api/analyses/" + id + "/pr-comment").with(admin()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value(containsString("CSRF")));
        assertTrue(api.calls.isEmpty());
    }

    @Test
    void aUserWithAGrantMayReadTheStateOfThatRepositoryOnly() throws Exception {
        long mine = analysis("acme/shop");
        long theirs = analysis("secret/repo");
        mvc.perform(post("/api/analyses/" + mine + "/pr-comment").with(admin()).with(csrf())).andExpect(status().isOk());
        mvc.perform(post("/api/analyses/" + theirs + "/pr-comment").with(admin()).with(csrf())).andExpect(status().isOk());
        mvc.perform(get("/api/analyses/" + mine + "/pr-comment").with(alice()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("POSTED"));
        mvc.perform(get("/api/analyses/" + theirs + "/pr-comment").with(alice()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("Forbidden"));
    }

    @Test
    void aUserWithoutAnyGrantSeesNothingAndAnAdminSeesEverything() throws Exception {
        long id = analysis("acme/shop");
        mvc.perform(post("/api/analyses/" + id + "/pr-comment").with(admin()).with(csrf())).andExpect(status().isOk());
        mvc.perform(get("/api/analyses/" + id + "/pr-comment").with(carol())).andExpect(status().isForbidden());
        mvc.perform(get("/api/analyses/" + id + "/pr-comment").with(admin())).andExpect(status().isOk());
    }

    @Test
    void unknownAnalysesAreNotFoundForAnAdmin() throws Exception {
        mvc.perform(get("/api/analyses/99999/pr-comment").with(admin())).andExpect(status().isNotFound());
        mvc.perform(post("/api/analyses/99999/pr-comment").with(admin()).with(csrf())).andExpect(status().isNotFound());
    }
}
