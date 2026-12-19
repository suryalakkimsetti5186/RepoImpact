package com.repoimpact.web;

import com.repoimpact.exec.TestExecutionRunner;
import com.repoimpact.exec.TestOutcome;
import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.ResultPage;
import com.repoimpact.store.TestExecutionResult;
import com.repoimpact.store.TestExecutionRun;
import com.repoimpact.store.TestExecutionStore;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Phase 7 endpoints: request a test execution, read its status and per-test results, and (ADMIN only) its build log.
 * Reading follows the Phase 6 rules for {@code /api/analyses/{id}/**}; requesting is ADMIN only.
 */
@RestController
public class TestExecutionController {

    static final int DEFAULT_PAGE_SIZE = 50;
    static final int MAX_PAGE_SIZE = 200;

    public static final String NOTICE = "Tests ran in an isolated sandbox against the analysed commit. Only the tests Phase 5 "
            + "selected were run; a passing result does not prove that the tests left out would pass.";

    private final AnalysisStore runs;
    private final TestExecutionStore store;
    private final TestExecutionRunner runner;

    public TestExecutionController(AnalysisStore runs, TestExecutionStore store, TestExecutionRunner runner) {
        this.runs = runs;
        this.store = store;
        this.runner = runner;
    }

    @GetMapping("/api/analyses/{id}/test-execution")
    @PreAuthorize("@analysisAccess.canRead(#id)")
    public ResponseEntity<Map<String, Object>> status(@PathVariable("id") long id) {
        if (runs.find(id).isEmpty()) {
            return error(404, "Analysis " + id + " not found");
        }
        Optional<TestExecutionRun> run = store.latest(id);
        if (run.isEmpty()) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("error", "No test execution has been requested for analysis " + id);
            body.put("status", "NOT_REQUESTED");
            return ResponseEntity.status(404).body(body);
        }
        return ResponseEntity.ok(describe(run.get()));
    }

    @GetMapping("/api/analyses/{id}/test-execution/results")
    @PreAuthorize("@analysisAccess.canRead(#id)")
    public ResponseEntity<Map<String, Object>> results(@PathVariable("id") long id,
                                                       @RequestParam(value = "outcome", required = false) String outcome,
                                                       @RequestParam(value = "page", defaultValue = "0") int page,
                                                       @RequestParam(value = "size", defaultValue = "" + DEFAULT_PAGE_SIZE) int size) {
        TestOutcome filter = null;
        if (outcome != null && !outcome.isBlank()) {
            try {
                filter = TestOutcome.valueOf(outcome.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return error(400, "Unknown outcome '" + outcome + "'; use PASSED, FAILED, ERROR, SKIPPED or NOT_RUN");
            }
        }
        if (page < 0) {
            return error(400, "page must be 0 or greater");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            return error(400, "size must be between 1 and " + MAX_PAGE_SIZE);
        }
        if (runs.find(id).isEmpty()) {
            return error(404, "Analysis " + id + " not found");
        }
        Optional<TestExecutionRun> run = store.latest(id);
        if (run.isEmpty()) {
            return error(404, "No test execution has been requested for analysis " + id);
        }
        ResultPage result = store.results(run.get().id(), filter, page, size);
        List<Map<String, Object>> items = new ArrayList<>();
        for (TestExecutionResult r : result.items()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("testId", r.testId());
            m.put("outcome", r.outcome().name());
            m.put("durationMillis", r.durationMillis());
            m.put("failureType", r.failureType());
            m.put("failureMessage", r.failureMessage());
            m.put("failureExcerpt", r.failureExcerpt());
            items.add(m);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("analysisId", id);
        body.put("runId", run.get().id());
        body.put("executionStatus", run.get().status().name());
        body.put("outcomeFilter", filter == null ? null : filter.name());
        body.put("page", result.page());
        body.put("size", result.size());
        body.put("total", result.total());
        body.put("results", items);
        return ResponseEntity.ok(body);
    }

    /** Build output can contain repository content, so only ADMIN may read it. */
    @GetMapping("/api/analyses/{id}/test-execution/log")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Map<String, Object>> log(@PathVariable("id") long id) {
        if (runs.find(id).isEmpty()) {
            return error(404, "Analysis " + id + " not found");
        }
        Optional<TestExecutionRun> run = store.latest(id);
        if (run.isEmpty()) {
            return error(404, "No test execution has been requested for analysis " + id);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("analysisId", id);
        body.put("runId", run.get().id());
        body.put("status", run.get().status().name());
        body.put("log", run.get().log());
        body.put("error", run.get().error());
        return ResponseEntity.ok(body);
    }

    @PostMapping("/api/analyses/{id}/test-execution")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Map<String, Object>> request(@PathVariable("id") long id,
                                                       @RequestParam(value = "includeOptional", defaultValue = "false") boolean includeOptional) {
        TestExecutionRunner.Requested r = runner.request(id, includeOptional);
        return switch (r.start()) {
            case NOT_FOUND -> error(404, r.message());
            case NOT_READY -> error(409, r.message());
            case BUSY -> error(503, r.message());
            case STARTED -> ResponseEntity.status(202).body(withMessage(describe(r.run()), r.message(), false));
            case EXISTING -> ResponseEntity.status(202).body(withMessage(describe(r.run()), r.message(), true));
            case RECORDED -> ResponseEntity.ok(withMessage(describe(r.run()), r.message(), false));
        };
    }

    // ------------------------------------------------------------------ helpers

    private static Map<String, Object> withMessage(Map<String, Object> body, String message, boolean existing) {
        body.put("message", message);
        body.put("existingRun", existing);
        return body;
    }

    /** The run without its log and internal error text; those are for the ADMIN-only log endpoint. */
    static Map<String, Object> describe(TestExecutionRun r) {
        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("selected", r.selected());
        counts.put("executed", r.executed());
        counts.put("passed", r.passed());
        counts.put("failed", r.failed());
        counts.put("errors", r.errors());
        counts.put("skipped", r.skipped());
        counts.put("notRun", r.notRun());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("runId", r.id());
        m.put("analysisId", r.analysisId());
        m.put("repository", r.repository());
        m.put("prNumber", r.prNumber());
        m.put("headCommit", r.headSha());
        m.put("status", r.status().name());
        m.put("reason", r.reason());
        m.put("buildTool", r.buildTool());
        m.put("includeOptional", r.includeOptional());
        m.put("counts", counts);
        m.put("selectedTests", r.selectedTestIds());
        m.put("queuedAt", iso(r.queuedAt()));
        m.put("startedAt", iso(r.startedAt()));
        m.put("finishedAt", iso(r.finishedAt()));
        m.put("durationMillis", r.durationMillis());
        m.put("notice", NOTICE);
        return m;
    }

    private static String iso(java.time.Instant t) {
        return t == null ? null : t.toString();
    }

    private static ResponseEntity<Map<String, Object>> error(int status, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", message);
        return ResponseEntity.status(status).body(body);
    }
}
