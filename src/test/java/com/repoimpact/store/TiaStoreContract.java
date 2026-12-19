package com.repoimpact.store;

import com.repoimpact.model.Confidence;
import com.repoimpact.tia.DiscoveredTest;
import com.repoimpact.tia.ImpactType;
import com.repoimpact.tia.MappingStrategy;
import com.repoimpact.tia.Recommendation;
import com.repoimpact.tia.TestConfidence;
import com.repoimpact.tia.TestDependency;
import com.repoimpact.tia.TestFramework;
import com.repoimpact.tia.TestImpact;
import com.repoimpact.tia.TestImpactReport;
import com.repoimpact.tia.TestImpactSummary;
import com.repoimpact.tia.TestKind;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Behaviour every {@link TestImpactStore} must have; run against each implementation. */
final class TiaStoreContract {

    static final String HEAD = "b".repeat(40);

    private TiaStoreContract() {
    }

    static long newRun(AnalysisStore runs, String delivery) {
        return runs.accept(StoreContract.pullRequest(delivery)).runId();
    }

    static DiscoveredTest test(String cls, String method, String inheritedFrom, boolean disabled) {
        String declaring = inheritedFrom == null ? cls : inheritedFrom;
        return new DiscoveredTest(cls + "#" + method + "()", cls, declaring, inheritedFrom, method,
                declaring + "#" + method + "()", "src/test/java/" + declaring.replace('.', '/') + ".java",
                cls.substring(0, cls.lastIndexOf('.')), TestFramework.JUNIT5, TestKind.PARAMETERIZED,
                List.of("ParameterizedTest", "ValueSource"), disabled);
    }

    static TestImpactReport sample(int variant) {
        DiscoveredTest a = test("shop.PaymentServiceTest", "processPayment", null, false);
        DiscoveredTest b = test("shop.OrderServiceTest", "createOrder", null, false);
        DiscoveredTest c = test("shop.HexCodecTest", "roundTrips", "shop.AbstractCodecTest", false);
        DiscoveredTest d = test("shop.SkippedTest", "off", null, true);
        List<DiscoveredTest> tests = variant == 1 ? List.of(a, b, c, d) : List.of(a, c);
        List<TestDependency> deps = variant == 1
                ? List.of(new TestDependency(a.testId(), "shop.PaymentService#processPayment(java.lang.String)",
                        Confidence.CONFIRMED, MappingStrategy.DIRECT_CALL, List.of(a.testId(), "shop.PaymentService#processPayment(java.lang.String)")),
                new TestDependency(b.testId(), "shop.OrderService#createOrder(java.lang.String)",
                        Confidence.INFERRED, MappingStrategy.LIFECYCLE, List.of("shop.OrderServiceTest#setUp()", "shop.OrderService#createOrder(java.lang.String)")),
                new TestDependency(c.testId(), "shop.Hidden#secret()", Confidence.UNKNOWN, MappingStrategy.REFLECTION,
                        List.of(c.testId(), "shop.Hidden#secret()")))
                : List.of();
        List<TestImpact> impacts = variant == 1
                ? List.of(new TestImpact(a.testId(), ImpactType.DIRECT, TestConfidence.HIGH, "Calls it", Recommendation.SELECTED, 2,
                        List.of(a.testId(), "p.A#a()", "p.B#b()")),
                new TestImpact(b.testId(), ImpactType.INDIRECT, TestConfidence.MEDIUM, "Through INFERRED", Recommendation.SELECTED, 3,
                        List.of(b.testId(), "p.A#a()")),
                new TestImpact(c.testId(), ImpactType.CANDIDATE, TestConfidence.LOW, "Naming only", Recommendation.OPTIONAL, 0, List.of(c.nodeId())))
                : List.of(new TestImpact(a.testId(), ImpactType.DIRECT, TestConfidence.HIGH, "Only this", Recommendation.SELECTED, 1,
                        List.of(a.testId())));
        Map<String, Integer> byConfidence = new LinkedHashMap<>();
        byConfidence.put("HIGH", 1);
        byConfidence.put("MEDIUM", variant == 1 ? 1 : 0);
        byConfidence.put("LOW", variant == 1 ? 1 : 0);
        Map<String, Integer> byType = new LinkedHashMap<>();
        byType.put("DIRECT", 1);
        byType.put("INDIRECT", variant == 1 ? 1 : 0);
        byType.put("CANDIDATE", variant == 1 ? 1 : 0);
        TestImpactSummary summary = new TestImpactSummary(variant == 1 ? 3 : 2, variant == 1 ? 1 : 0, 2, 5, impacts.size() - (variant == 1 ? 1 : 0),
                variant == 1 ? 1 : 0, 0, 0, byConfidence, byType, 0.25, 0.125, 42);
        return new TestImpactReport(tests, deps, impacts, summary, variant == 1 ? List.of("one warning", "another") : List.of());
    }

    static void completedResultsRoundTrip(AnalysisStore runs, TestImpactStore store) {
        long id = newRun(runs, "d1");
        store.markRunning(id, HEAD);
        assertEquals(TiaStatus.RUNNING, store.findRun(id).orElseThrow().status());
        assertTrue(store.report(id).isEmpty());

        TestImpactReport report = sample(1);
        store.complete(id, HEAD, report);

        TiaRun run = store.findRun(id).orElseThrow();
        assertEquals(TiaStatus.COMPLETED, run.status());
        assertEquals(HEAD, run.headSha());
        assertNull(run.error());
        assertNotNull(run.finishedAt());
        assertEquals(report.summary(), run.summary());
        TestImpactReport read = store.report(id).orElseThrow();
        assertEquals(report.tests(), read.tests());
        assertEquals(report.dependencies(), read.dependencies());
        assertEquals(report.impacts(), read.impacts());
        assertEquals(report.summary(), read.summary());
        assertEquals(report.warnings(), read.warnings());
    }

    static void inheritedAndDisabledTestsKeepTheirDetails(AnalysisStore runs, TestImpactStore store) {
        long id = newRun(runs, "d1");
        store.complete(id, HEAD, sample(1));
        List<DiscoveredTest> tests = store.report(id).orElseThrow().tests();
        DiscoveredTest inherited = tests.stream().filter(t -> t.inheritedFrom() != null).findFirst().orElseThrow();
        assertEquals("shop.AbstractCodecTest", inherited.inheritedFrom());
        assertEquals(List.of("ParameterizedTest", "ValueSource"), inherited.annotations());
        assertEquals(TestKind.PARAMETERIZED, inherited.kind());
        assertTrue(tests.stream().anyMatch(DiscoveredTest::disabled));
        assertTrue(tests.stream().anyMatch(t -> t.inheritedFrom() == null));
    }

    static void recomputingReplacesEveryRowWithoutDuplicates(AnalysisStore runs, TestImpactStore store) {
        long id = newRun(runs, "d1");
        store.complete(id, HEAD, sample(1));
        store.complete(id, HEAD, sample(1));
        TestImpactReport twice = store.report(id).orElseThrow();
        assertEquals(sample(1).tests(), twice.tests(), "repeating the same recomputation leaves exactly one copy");
        assertEquals(sample(1).impacts(), twice.impacts());
        assertEquals(sample(1).dependencies(), twice.dependencies());

        store.complete(id, HEAD, sample(2));
        TestImpactReport replaced = store.report(id).orElseThrow();
        assertEquals(sample(2).tests(), replaced.tests(), "a different result replaces the old one entirely");
        assertEquals(sample(2).impacts(), replaced.impacts());
        assertTrue(replaced.dependencies().isEmpty());
        assertEquals(sample(2).summary(), replaced.summary());
    }

    static void failureIsRecordedAndEarlierResultsSurviveUntilReplaced(AnalysisStore runs, TestImpactStore store) {
        long id = newRun(runs, "d1");
        store.complete(id, HEAD, sample(1));
        store.markRunning(id, HEAD);
        store.fail(id, HEAD, "git exploded");
        TiaRun run = store.findRun(id).orElseThrow();
        assertEquals(TiaStatus.FAILED, run.status());
        assertEquals("git exploded", run.error());
        assertEquals(sample(1).impacts(), store.report(id).orElseThrow().impacts());
    }

    static void failureWithoutAnEarlierRunCreatesTheState(AnalysisStore runs, TestImpactStore store) {
        long id = newRun(runs, "d1");
        store.fail(id, HEAD, "early failure");
        assertEquals(TiaStatus.FAILED, store.findRun(id).orElseThrow().status());
        assertTrue(store.report(id).isEmpty());
    }

    static void resultsBelongToTheirOwnAnalysis(AnalysisStore runs, TestImpactStore store) {
        long first = newRun(runs, "d1");
        long second = newRun(runs, "d2");
        store.complete(first, HEAD, sample(1));
        store.complete(second, HEAD, sample(2));
        assertEquals(sample(1).tests(), store.report(first).orElseThrow().tests());
        assertEquals(sample(2).tests(), store.report(second).orElseThrow().tests());
    }

    static void unknownAnalysesAreEmpty(TestImpactStore store) {
        assertTrue(store.findRun(12345).isEmpty());
        assertTrue(store.report(12345).isEmpty());
    }

    static void anEmptyReportIsStoredAsCompleted(AnalysisStore runs, TestImpactStore store) {
        long id = newRun(runs, "d1");
        TestImpactSummary empty = new TestImpactSummary(0, 0, 0, 0, 0, 0, 0, 0, new LinkedHashMap<>(), new LinkedHashMap<>(), 0, 0, 1);
        store.complete(id, HEAD, new TestImpactReport(List.of(), List.of(), List.of(), empty, List.of()));
        assertEquals(TiaStatus.COMPLETED, store.findRun(id).orElseThrow().status());
        assertTrue(store.report(id).orElseThrow().tests().isEmpty());
    }
}
