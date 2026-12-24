package com.repoimpact.web;

import com.repoimpact.exec.Redactor;
import com.repoimpact.metrics.MetricsRegistry;
import com.repoimpact.ops.CancelService;
import com.repoimpact.ops.DatabaseMetrics;
import com.repoimpact.ops.OpsMetrics;
import com.repoimpact.ops.OpsService;
import com.repoimpact.ops.OpsSettings;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemoryTestExecutionStore;
import com.repoimpact.store.InMemoryTestImpactStore;
import com.repoimpact.store.InMemoryWorkflowHistory;
import com.repoimpact.store.StoreFixtures;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Clock;
import java.util.Optional;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The 7.5d HTTP layer without security (security is covered by OpsSecurityTest): status codes and bodies. */
class OpsControllersTest {

    private final InMemoryWorkflowHistory history = new InMemoryWorkflowHistory();
    private final InMemoryAnalysisStore runs = new InMemoryAnalysisStore(Clock.systemUTC(), history);
    private final InMemoryTestImpactStore tia = new InMemoryTestImpactStore();
    private final InMemoryTestExecutionStore executions = new InMemoryTestExecutionStore(Clock.systemUTC(), history);
    private final MetricsRegistry registry = new MetricsRegistry();

    private MockMvc mvc(boolean metricsEnabled) {
        OpsSettings settings = new OpsSettings(metricsEnabled, 900);
        OpsService ops = new OpsService(runs, tia, executions, history, Optional::empty, Optional::empty, settings,
                new OpsService.Components(false, false, false, false), Clock.systemUTC());
        OpsMetrics metrics = new OpsMetrics(registry, new DatabaseMetrics(runs, tia, executions, Optional::empty, Clock.systemUTC()), "node-a");
        CancelService cancel = new CancelService(runs, () -> Optional.of(executions), Optional::empty, new Redactor(), registry);
        return MockMvcBuilders.standaloneSetup(new AnalysisOpsController(ops, cancel), new OpsController(ops, metrics, settings)).build();
    }

    private long pending(String d) {
        return runs.accept(StoreFixtures.pullRequest(d)).runId();
    }

    @Test
    void statusRetriesAndEventsAnswer404ForAnUnknownAnalysis() throws Exception {
        for (String path : new String[]{"status", "retries", "events"}) {
            mvc(true).perform(get("/api/analyses/999/" + path)).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.error").value("Analysis 999 not found"));
        }
    }

    @Test
    void statusRetriesAndEventsDescribeAnAnalysis() throws Exception {
        long id = pending("d1");
        mvc(true).perform(get("/api/analyses/" + id + "/status")).andExpect(status().isOk())
                .andExpect(jsonPath("$.analysis.status").value("PENDING"))
                .andExpect(jsonPath("$.cancellable.analysis").value(true));
        mvc(true).perform(get("/api/analyses/" + id + "/retries")).andExpect(status().isOk())
                .andExpect(jsonPath("$.retriesEnabled").value(false));
        mvc(true).perform(get("/api/analyses/" + id + "/events")).andExpect(status().isOk())
                .andExpect(jsonPath("$.events", hasSize(1)))
                .andExpect(jsonPath("$.events[0].to").value("PENDING"));
    }

    @Test
    void eventLimitIsValidated() throws Exception {
        long id = pending("d1");
        mvc(true).perform(get("/api/analyses/" + id + "/events").param("limit", "0")).andExpect(status().isBadRequest());
        mvc(true).perform(get("/api/analyses/" + id + "/events").param("limit", "501")).andExpect(status().isBadRequest());
        mvc(true).perform(get("/api/analyses/" + id + "/events").param("limit", "500")).andExpect(status().isOk());
    }

    @Test
    void cancellingAPendingAnalysisIs200AndRunningIs409AndUnknownIs404() throws Exception {
        long id = pending("d1");
        mvc(true).perform(post("/api/analyses/" + id + "/cancel").contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"oops\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("CANCELLED"))
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        mvc(true).perform(post("/api/analyses/" + id + "/cancel")).andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ALREADY_CANCELLED"));
        long running = pending("d2");
        runs.markRunning(running);
        mvc(true).perform(post("/api/analyses/" + running + "/cancel")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.outcome").value("RUNNING"))
                .andExpect(jsonPath("$.error").value("A running analysis cannot be cancelled."));
        mvc(true).perform(post("/api/analyses/12345/cancel")).andExpect(status().isNotFound());
    }

    @Test
    void aTooLongReasonIsRejected() throws Exception {
        long id = pending("d1");
        mvc(true).perform(post("/api/analyses/" + id + "/cancel").contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"" + "x".repeat(201) + "\"}")).andExpect(status().isBadRequest());
        mvc(true).perform(post("/api/analyses/" + id + "/test-execution/cancel").contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"" + "x".repeat(201) + "\"}")).andExpect(status().isBadRequest());
        mvc(true).perform(get("/api/analyses/" + id + "/status")).andExpect(jsonPath("$.analysis.status").value("PENDING"));
    }

    @Test
    void cancellingAnExecutionThatWasNeverRequestedIs404() throws Exception {
        long id = pending("d1");
        mvc(true).perform(post("/api/analyses/" + id + "/test-execution/cancel")).andExpect(status().isNotFound());
    }

    @Test
    void jobsHealthAndMetrics() throws Exception {
        pending("d1");
        mvc(true).perform(get("/api/ops/jobs")).andExpect(status().isOk()).andExpect(jsonPath("$.count").value(1))
                .andExpect(content().string(not(containsString("acme"))));
        mvc(true).perform(get("/api/ops/jobs").param("kind", "bogus")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("The request is invalid."));
        mvc(true).perform(get("/api/ops/health")).andExpect(status().isOk()).andExpect(jsonPath("$.database").value("UP"));
        mvc(true).perform(get("/api/ops/metrics")).andExpect(status().isOk())
                .andExpect(jsonPath("$.instance").value("node-a"))
                .andExpect(jsonPath("$.families[?(@.name=='repoimpact_jobs')].source").value("database"));
        mvc(true).perform(get("/api/ops/metrics/prometheus")).andExpect(status().isOk())
                .andExpect(content().string(containsString("# TYPE repoimpact_jobs gauge")))
                .andExpect(content().contentTypeCompatibleWith("text/plain"));
    }

    @Test
    void metricsEndpointsAre404WhenDisabledButHealthStillWorks() throws Exception {
        mvc(false).perform(get("/api/ops/metrics")).andExpect(status().isNotFound());
        mvc(false).perform(get("/api/ops/metrics/prometheus")).andExpect(status().isNotFound());
        mvc(false).perform(get("/api/ops/health")).andExpect(status().isOk());
    }
}
