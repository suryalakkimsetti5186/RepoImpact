package com.repoimpact.security;

import com.repoimpact.exec.ExecutionFixtures;
import com.repoimpact.exec.Redactor;
import com.repoimpact.metrics.MetricsRegistry;
import com.repoimpact.ops.CancelService;
import com.repoimpact.ops.DatabaseMetrics;
import com.repoimpact.ops.OpsMetrics;
import com.repoimpact.ops.OpsService;
import com.repoimpact.ops.OpsSettings;
import com.repoimpact.security.SecurityProperties.Account;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemoryTestExecutionStore;
import com.repoimpact.store.InMemoryTestImpactStore;
import com.repoimpact.store.InMemoryWorkflowHistory;
import com.repoimpact.store.StoreFixtures;
import com.repoimpact.web.AnalysisOpsController;
import com.repoimpact.web.ApiExceptionHandler;
import com.repoimpact.web.OpsController;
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
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The real security chain (Phase 6) in front of the 7.5d endpoints: login, roles, repository grants, ADMIN-only
 * operations and cancellation, and CSRF on the POST routes.
 */
@SpringJUnitWebConfig(OpsSecurityTest.Config.class)
// csrf() swaps the CSRF repository of the shared filter for the rest of the context's life (see SecurityIntegrationTest)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class OpsSecurityTest {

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
                    new Account("carol", enc.encode("carol-pw"), List.of("USER"), List.of())));
            return p;
        }

        @Bean
        InMemoryWorkflowHistory history() {
            return new InMemoryWorkflowHistory();
        }

        @Bean
        InMemoryAnalysisStore analysisStore(InMemoryWorkflowHistory history) {
            return new InMemoryAnalysisStore(Clock.systemUTC(), history);
        }

        @Bean
        InMemoryTestImpactStore testImpactStore() {
            return new InMemoryTestImpactStore();
        }

        @Bean
        InMemoryTestExecutionStore testExecutionStore(InMemoryWorkflowHistory history) {
            return new InMemoryTestExecutionStore(Clock.systemUTC(), history);
        }

        @Bean
        OpsService opsService(InMemoryAnalysisStore runs, InMemoryTestImpactStore tia, InMemoryTestExecutionStore executions,
                              InMemoryWorkflowHistory history) {
            return new OpsService(runs, tia, executions, history, Optional::empty, Optional::empty, OpsSettings.defaults(),
                    new OpsService.Components(false, false, false, false), Clock.systemUTC());
        }

        @Bean
        AnalysisOpsController analysisOpsController(OpsService ops, InMemoryAnalysisStore runs, InMemoryTestExecutionStore executions) {
            return new AnalysisOpsController(ops, new CancelService(runs, () -> Optional.of(executions), Optional::empty,
                    new Redactor(), new MetricsRegistry()));
        }

        @Bean
        OpsController opsController(OpsService ops, InMemoryAnalysisStore runs, InMemoryTestImpactStore tia,
                                    InMemoryTestExecutionStore executions) {
            OpsMetrics metrics = new OpsMetrics(new MetricsRegistry(),
                    new DatabaseMetrics(runs, tia, executions, Optional::empty, Clock.systemUTC()), "node-a");
            return new OpsController(ops, metrics, OpsSettings.defaults());
        }
    }

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private InMemoryAnalysisStore runs;
    @Autowired
    private InMemoryTestImpactStore tia;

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
        return ExecutionFixtures.completedAnalysis(runs, tia, repository, "ops-" + DELIVERIES.incrementAndGet());
    }

    private long pending() {
        return runs.accept(StoreFixtures.pullRequest("ops-p-" + DELIVERIES.incrementAndGet())).runId();
    }

    private static final List<String> OPS_GETS = List.of("/api/ops/jobs", "/api/ops/health", "/api/ops/metrics",
            "/api/ops/metrics/prometheus");

    // ---- authentication

    @Test
    void everyNewEndpointNeedsLogin() throws Exception {
        long id = analysis("acme/shop");
        for (String path : List.of("status", "retries", "events")) {
            mvc.perform(get("/api/analyses/" + id + "/" + path)).andExpect(status().isUnauthorized());
        }
        for (String path : OPS_GETS) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
        }
        mvc.perform(post("/api/analyses/" + id + "/cancel").with(csrf())).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/analyses/" + id + "/test-execution/cancel").with(csrf())).andExpect(status().isUnauthorized());
    }

    // ---- repository-scoped reads

    @Test
    void aUserWithAGrantReadsStatusRetriesAndEvents() throws Exception {
        long id = analysis("acme/shop");
        for (String path : List.of("status", "retries", "events")) {
            mvc.perform(get("/api/analyses/" + id + "/" + path).with(alice())).andExpect(status().isOk());
        }
    }

    @Test
    void aUserIsRefusedStatusRetriesAndEventsOfOtherRepositories() throws Exception {
        long theirs = analysis("secret/repo");
        for (String path : List.of("status", "retries", "events")) {
            mvc.perform(get("/api/analyses/" + theirs + "/" + path).with(alice()))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.error").value("Forbidden"));
            mvc.perform(get("/api/analyses/" + theirs + "/" + path).with(carol())).andExpect(status().isForbidden());
            mvc.perform(get("/api/analyses/" + theirs + "/" + path).with(admin())).andExpect(status().isOk());
        }
    }

    @Test
    void anUnknownAnalysisIs404ForAnyLoggedInUser() throws Exception {
        mvc.perform(get("/api/analyses/99999/status").with(alice())).andExpect(status().isNotFound());
        mvc.perform(get("/api/analyses/99999/status").with(admin())).andExpect(status().isNotFound());
    }

    // ---- operations are ADMIN only

    @Test
    void operationsEndpointsAreAdminOnly() throws Exception {
        for (String path : OPS_GETS) {
            mvc.perform(get(path).with(alice())).andExpect(status().isForbidden());
            mvc.perform(get(path).with(carol())).andExpect(status().isForbidden());
            mvc.perform(get(path).with(admin())).andExpect(status().isOk());
        }
        mvc.perform(get("/api/ops/metrics/prometheus").with(admin())).andExpect(content().contentTypeCompatibleWith("text/plain"));
    }

    @Test
    void anUnlistedOpsRouteIsNeverOpenToAUser() throws Exception {
        mvc.perform(get("/api/ops/anything-else").with(alice())).andExpect(status().isForbidden());
        mvc.perform(get("/api/ops/anything-else")).andExpect(status().isUnauthorized());
    }

    @Test
    void opsJobsDoNotExposeRepositoryNames() throws Exception {
        pending();
        mvc.perform(get("/api/ops/jobs").with(admin())).andExpect(status().isOk())
                .andExpect(content().string(not(containsString("acme/shop"))));
    }

    @Test
    void invalidOpsFiltersAre400() throws Exception {
        mvc.perform(get("/api/ops/jobs").param("kind", "bogus").with(admin())).andExpect(status().isBadRequest());
    }

    // ---- cancellation

    @Test
    void onlyAnAdminMayCancelAndTheRequestNeedsACsrfToken() throws Exception {
        long id = pending();
        mvc.perform(post("/api/analyses/" + id + "/cancel").with(alice()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post("/api/analyses/" + id + "/cancel").with(carol()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post("/api/analyses/" + id + "/cancel").with(admin())).andExpect(status().isForbidden());
        assertEquals("PENDING", runs.find(id).orElseThrow().status().name(), "nothing was cancelled by the refused requests");
        mvc.perform(post("/api/analyses/" + id + "/cancel").with(admin()).with(csrf())).andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("CANCELLED"));
        assertEquals("CANCELLED", runs.find(id).orElseThrow().status().name());
    }

    @Test
    void cancellingAnExecutionIsAdminOnlyToo() throws Exception {
        long id = pending();
        mvc.perform(post("/api/analyses/" + id + "/test-execution/cancel").with(alice()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post("/api/analyses/" + id + "/test-execution/cancel").with(admin()).with(csrf())).andExpect(status().isNotFound());
    }

    @Test
    void aRunningAnalysisAnswers409ToAnAdmin() throws Exception {
        long id = pending();
        runs.markRunning(id);
        mvc.perform(post("/api/analyses/" + id + "/cancel").with(admin()).with(csrf())).andExpect(status().isConflict())
                .andExpect(jsonPath("$.outcome").value("RUNNING"));
        assertEquals("RUNNING", runs.find(id).orElseThrow().status().name());
    }
}
