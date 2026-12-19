package com.repoimpact.web;

import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.RunRecord;
import com.repoimpact.store.TestImpactStore;
import com.repoimpact.store.TiaRun;
import com.repoimpact.store.TiaStatus;
import com.repoimpact.tia.DiscoveredTest;
import com.repoimpact.tia.Recommendation;
import com.repoimpact.tia.SelectionMode;
import com.repoimpact.tia.TestConfidence;
import com.repoimpact.tia.TestImpact;
import com.repoimpact.tia.TestImpactReport;
import com.repoimpact.tia.TestImpactRunner;
import com.repoimpact.tia.TestSelector;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** Phase 5 endpoints: discovered tests, test impact, summary, and recomputation. */
@RestController
public class TestImpactController {

    private final AnalysisStore runs;
    private final TestImpactStore store;
    private final TestImpactRunner runner;

    public TestImpactController(AnalysisStore runs, TestImpactStore store, TestImpactRunner runner) {
        this.runs = runs;
        this.store = store;
        this.runner = runner;
    }

    @GetMapping("/api/analyses/{id}/tests")
    @PreAuthorize("@analysisAccess.canRead(#id)")
    public ResponseEntity<Map<String, Object>> tests(@PathVariable("id") long id) {
        Ready ready = ready(id);
        if (ready.error != null) {
            return ready.error;
        }
        List<Map<String, Object>> tests = new ArrayList<>();
        for (DiscoveredTest t : ready.report.tests()) {
            tests.add(describe(t));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("analysisId", id);
        body.put("headCommit", ready.run.headSha());
        body.put("count", tests.size());
        body.put("tests", tests);
        return ResponseEntity.ok(body);
    }

    @GetMapping("/api/analyses/{id}/test-impact")
    @PreAuthorize("@analysisAccess.canRead(#id)")
    public ResponseEntity<Map<String, Object>> impact(@PathVariable("id") long id,
                                                      @RequestParam(value = "confidence", required = false) String confidence,
                                                      @RequestParam(value = "mode", defaultValue = "selective") String mode) {
        TestConfidence filter = null;
        if (confidence != null && !confidence.isBlank()) {
            try {
                filter = TestConfidence.valueOf(confidence.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return error(400, "Unknown confidence '" + confidence + "'; use HIGH, MEDIUM or LOW");
            }
        }
        SelectionMode selection;
        try {
            selection = SelectionMode.valueOf(mode.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return error(400, "Unknown mode '" + mode + "'; use selective or conservative");
        }
        Ready ready = ready(id);
        if (ready.error != null) {
            return ready.error;
        }
        TestImpactReport report = ready.report;
        Map<String, DiscoveredTest> byId = new HashMap<>();
        report.tests().forEach(t -> byId.put(t.testId(), t));

        List<Map<String, Object>> recommended = new ArrayList<>();
        List<Map<String, Object>> candidates = new ArrayList<>();
        List<String> unmapped = new ArrayList<>();
        for (TestImpact i : report.impacts()) {
            if (i.recommendation() == Recommendation.UNMAPPED) {
                unmapped.add(i.testId());
            } else if (filter == null || i.confidence() == filter) {
                (i.recommendation() == Recommendation.SELECTED ? recommended : candidates).add(describe(i, byId.get(i.testId())));
            }
        }
        List<String> executionList = TestSelector.select(report.impacts(), selection).stream().map(TestImpact::testId).toList();

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("analysisId", id);
        body.put("baseCommit", ready.run.baseSha());
        body.put("compareBaseCommit", ready.run.compareBaseSha());
        body.put("headCommit", ready.run.headSha());
        body.put("changedMethods", report.summary().changedMethods());
        body.put("affectedTests", report.summary().selected() + report.summary().optional());
        body.put("recommendedTests", recommended);
        body.put("additionalCandidates", candidates.size());
        body.put("candidateTests", candidates);
        body.put("unmappedTests", unmapped);
        body.put("mode", selection.name());
        body.put("executionList", executionList);
        body.put("notice", TestImpactReport.NOTICE);
        return ResponseEntity.ok(body);
    }

    @GetMapping("/api/analyses/{id}/test-impact/summary")
    @PreAuthorize("@analysisAccess.canRead(#id)")
    public ResponseEntity<Map<String, Object>> summary(@PathVariable("id") long id) {
        Ready ready = ready(id);
        if (ready.error != null) {
            return ready.error;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("analysisId", id);
        body.put("headCommit", ready.run.headSha());
        body.put("summary", ready.report.summary());
        body.put("notice", TestImpactReport.NOTICE);
        return ResponseEntity.ok(body);
    }

    @PostMapping("/api/analyses/{id}/test-impact/recompute")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Map<String, Object>> recompute(@PathVariable("id") long id) {
        TestImpactRunner.Start start = runner.recompute(id);
        return switch (start) {
            case NOT_FOUND -> error(404, "Analysis " + id + " not found");
            case NOT_READY -> error(409, "Analysis " + id + " has not completed, so there is nothing to recompute from");
            case BUSY -> error(503, "Too many analyses are queued; try again shortly");
            case ALREADY_RUNNING -> accepted("RUNNING", "A test impact analysis for this run is already in progress");
            case STARTED -> accepted("STARTED", "Recomputation started");
        };
    }

    // ------------------------------------------------------------------ helpers

    private record Ready(RunRecord run, TestImpactReport report, ResponseEntity<Map<String, Object>> error) {
    }

    private Ready ready(long id) {
        Optional<RunRecord> run = runs.find(id);
        if (run.isEmpty()) {
            return new Ready(null, null, error(404, "Analysis " + id + " not found"));
        }
        Optional<TiaRun> state = store.findRun(id);
        if (state.isEmpty()) {
            return new Ready(null, null, notReady("NOT_COMPUTED", "Test impact has not been computed for this analysis", null));
        }
        TiaRun tia = state.get();
        if (tia.status() != TiaStatus.COMPLETED) {
            return new Ready(null, null, notReady(tia.status().name(), tia.status() == TiaStatus.RUNNING
                    ? "Test impact analysis is still running" : "Test impact analysis failed", tia.error()));
        }
        Optional<TestImpactReport> report = store.report(id);
        if (report.isEmpty()) {
            return new Ready(null, null, notReady("NOT_COMPUTED", "Test impact results are missing", null));
        }
        return new Ready(run.get(), report.get(), null);
    }

    private static Map<String, Object> describe(DiscoveredTest t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("testId", t.testId());
        m.put("className", t.className());
        m.put("methodName", t.methodName());
        m.put("framework", t.framework().name());
        m.put("kind", t.kind().name());
        m.put("file", t.file());
        m.put("packageName", t.packageName());
        m.put("annotations", t.annotations());
        m.put("inheritedFrom", t.inheritedFrom());
        m.put("disabled", t.disabled());
        return m;
    }

    private static Map<String, Object> describe(TestImpact i, DiscoveredTest t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("testId", i.testId());
        m.put("className", t == null ? null : t.className());
        m.put("methodName", t == null ? null : t.methodName());
        m.put("impactType", i.impactType().name());
        m.put("confidence", i.confidence().name());
        m.put("recommendation", i.recommendation().name());
        m.put("reason", i.reason());
        m.put("distance", i.distance());
        m.put("callPath", i.path());
        return m;
    }

    private static ResponseEntity<Map<String, Object>> error(int status, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", message);
        return ResponseEntity.status(status).body(body);
    }

    private static ResponseEntity<Map<String, Object>> notReady(String status, String message, String detail) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", message);
        body.put("status", status);
        if (detail != null) {
            body.put("detail", detail);
        }
        return ResponseEntity.status(409).body(body);
    }

    private static ResponseEntity<Map<String, Object>> accepted(String status, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", status);
        body.put("message", message);
        return ResponseEntity.status(202).body(body);
    }
}
