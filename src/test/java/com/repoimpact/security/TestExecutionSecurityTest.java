package com.repoimpact.security;

import com.repoimpact.exec.ExecutionFixtures;
import com.repoimpact.exec.ExecutionPlanner;
import com.repoimpact.exec.ExecutionSettings;
import com.repoimpact.exec.ExecutionStatus;
import com.repoimpact.exec.Redactor;
import com.repoimpact.exec.TestExecutionRunner;
import com.repoimpact.exec.TestOutcome;
import com.repoimpact.security.SecurityProperties.Account;
import com.repoimpact.store.ExecutionFinish;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemoryTestExecutionStore;
import com.repoimpact.store.InMemoryTestImpactStore;
import com.repoimpact.store.NewExecutionRun;
import com.repoimpact.store.TestExecutionResult;
import com.repoimpact.web.ApiExceptionHandler;
import com.repoimpact.web.TestExecutionController;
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

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The real security chain (Phase 6) in front of the Phase 7.2 execution endpoints: login, roles, repository grants,
 * the ADMIN-only log and request endpoints, CSRF, and that execution stays off. Execution is disabled in this
 * configuration, so no sandbox exists and nothing can run.
 */
@SpringJUnitWebConfig(TestExecutionSecurityTest.Config.class)
// csrf() swaps the CSRF repository of the shared filter for the rest of the context's life (see SecurityIntegrationTest)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class TestExecutionSecurityTest {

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
        TestExecutionRunner testExecutionRunner(InMemoryAnalysisStore runs, InMemoryTestImpactStore tia,
                                                InMemoryTestExecutionStore store) {
            return new TestExecutionRunner(runs, tia, store, command -> {
                throw new AssertionError("nothing may be scheduled while execution is disabled");
            }, false, () -> {
                throw new AssertionError("no sandbox may be built while execution is disabled");
            }, (run, target) -> {
                throw new AssertionError("nothing may be exported while execution is disabled");
            }, run -> Optional.empty(), new Redactor(), 5, null);
        }

        @Bean
        TestExecutionController testExecutionController(InMemoryAnalysisStore runs, InMemoryTestExecutionStore store,
                                                        TestExecutionRunner runner) {
            return new TestExecutionController(runs, store, runner);
        }
    }

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private InMemoryAnalysisStore runs;
    @Autowired
    private InMemoryTestImpactStore tia;
    @Autowired
    private InMemoryTestExecutionStore executions;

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
        return ExecutionFixtures.completedAnalysis(runs, tia, repository, "sec7-" + DELIVERIES.incrementAndGet());
    }

    /** An analysis with a finished execution whose log holds text that only an ADMIN may see. */
    private long analysisWithExecution(String repository) {
        long id = analysis(repository);
        long run = executions.enqueue(new NewExecutionRun(id, repository, 3, ExecutionFixtures.HEAD, false,
                ExecutionStatus.QUEUED, null, List.of("shop.A#a()"))).run().id();
        executions.markRunning(run);
        executions.finish(run, new ExecutionFinish(ExecutionStatus.COMPLETED, "ok", "MAVEN", 1, 1, 1, 0, 0, 0, 0, 5,
                "PRIVATE-BUILD-LOG", null),
                List.of(new TestExecutionResult("shop.A#a()", TestOutcome.PASSED, 5, null, null, null)));
        return id;
    }

    // ---- authentication

    @Test
    void everyExecutionEndpointNeedsLogin() throws Exception {
        long id = analysisWithExecution("acme/shop");
        for (String path : List.of("", "/results", "/log")) {
            mvc.perform(get("/api/analyses/" + id + "/test-execution" + path)).andExpect(status().isUnauthorized());
        }
        mvc.perform(post("/api/analyses/" + id + "/test-execution").with(csrf())).andExpect(status().isUnauthorized());
    }

    // ---- reading

    @Test
    void aUserWithAGrantReadsStatusAndResults() throws Exception {
        long id = analysisWithExecution("acme/shop");
        mvc.perform(get("/api/analyses/" + id + "/test-execution").with(alice()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(content().string(not(containsString("PRIVATE-BUILD-LOG"))));
        mvc.perform(get("/api/analyses/" + id + "/test-execution/results").with(alice()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1));
    }

    @Test
    void aUserIsRefusedExecutionDataOfOtherRepositories() throws Exception {
        long theirs = analysisWithExecution("secret/repo");
        for (String path : List.of("", "/results", "/log")) {
            mvc.perform(get("/api/analyses/" + theirs + "/test-execution" + path).with(alice()))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error").value("Forbidden"));
        }
    }

    @Test
    void aUserWithoutAnyGrantSeesNothing() throws Exception {
        long id = analysisWithExecution("acme/shop");
        mvc.perform(get("/api/analyses/" + id + "/test-execution").with(carol())).andExpect(status().isForbidden());
        mvc.perform(get("/api/analyses/" + id + "/test-execution/results").with(carol())).andExpect(status().isForbidden());
    }

    @Test
    void onlyAnAdminMayReadTheBuildLogEvenForAGrantedRepository() throws Exception {
        long id = analysisWithExecution("acme/shop");
        mvc.perform(get("/api/analyses/" + id + "/test-execution/log").with(alice()))
                .andExpect(status().isForbidden())
                .andExpect(content().string(not(containsString("PRIVATE-BUILD-LOG"))));
        mvc.perform(get("/api/analyses/" + id + "/test-execution/log").with(admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.log").value("PRIVATE-BUILD-LOG"));
    }

    @Test
    void anAdminSeesEverythingAndUnknownAnalysesAreNotFound() throws Exception {
        long id = analysisWithExecution("secret/repo");
        mvc.perform(get("/api/analyses/" + id + "/test-execution").with(admin())).andExpect(status().isOk());
        mvc.perform(get("/api/analyses/99999/test-execution").with(admin())).andExpect(status().isNotFound());
        mvc.perform(get("/api/analyses/99999/test-execution/log").with(admin())).andExpect(status().isNotFound());
    }

    // ---- requesting an execution

    @Test
    void onlyAnAdminMayRequestAnExecution() throws Exception {
        long id = analysis("acme/shop");
        mvc.perform(post("/api/analyses/" + id + "/test-execution").with(alice()).with(csrf()))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/analyses/" + id + "/test-execution").with(carol()).with(csrf()))
                .andExpect(status().isForbidden());
        assertTrue(executions.latest(id).isEmpty(), "a refused request creates nothing");
        mvc.perform(post("/api/analyses/" + id + "/test-execution").with(admin()).with(csrf()))
                .andExpect(status().isOk());
    }

    @Test
    void whileDisabledAnAdminRequestIsRecordedAsNotExecutedWithHttp200() throws Exception {
        long id = analysis("acme/shop");
        mvc.perform(post("/api/analyses/" + id + "/test-execution").with(admin()).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("NOT_EXECUTED"))
                .andExpect(jsonPath("$.reason").value(containsString("EXECUTION_DISABLED")));
        assertEquals(ExecutionStatus.NOT_EXECUTED, executions.latest(id).orElseThrow().status());
    }

    @Test
    void aRequestWithoutACsrfTokenIsForbiddenEvenForAnAdmin() throws Exception {
        long id = analysis("acme/shop");
        mvc.perform(post("/api/analyses/" + id + "/test-execution").with(admin()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value(containsString("CSRF")));
        assertTrue(executions.latest(id).isEmpty());
    }

    @Test
    void anUnknownAnalysisIsNotFoundForAnAdminRequest() throws Exception {
        mvc.perform(post("/api/analyses/99999/test-execution").with(admin()).with(csrf())).andExpect(status().isNotFound());
    }
}
