package com.repoimpact.exec;

import com.repoimpact.tia.DiscoveredTest;
import com.repoimpact.tia.ImpactType;
import com.repoimpact.tia.Recommendation;
import com.repoimpact.tia.TestConfidence;
import com.repoimpact.tia.TestFramework;
import com.repoimpact.tia.TestImpact;
import com.repoimpact.tia.TestImpactReport;
import com.repoimpact.tia.TestKind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The bridge from a Phase 5 report to a runnable plan. The report is hand-built, not produced by the analyzer. */
class SelectedTestsTest {

    @TempDir
    Path tree;

    private static DiscoveredTest test(String cls, String method, TestKind kind, boolean disabled) {
        String pkg = cls.substring(0, cls.lastIndexOf('.'));
        return new DiscoveredTest(cls + "#" + method + "()", cls, cls, null, method, "node", "src/test/java/"
                + cls.replace('.', '/') + ".java", pkg, TestFramework.JUNIT5, kind, List.of("Test"), disabled);
    }

    private static TestImpact impact(DiscoveredTest t, Recommendation r) {
        return new TestImpact(t.testId(), ImpactType.DIRECT, TestConfidence.HIGH, "r", r, 1, List.of());
    }

    private static TestImpactReport report(List<DiscoveredTest> tests, List<TestImpact> impacts) {
        return new TestImpactReport(tests, List.of(), impacts, null, List.of());
    }

    @Test
    void onlySelectedTestsAreIncludedByDefault() {
        DiscoveredTest a = test("a.ATest", "one", TestKind.STANDARD, false);
        DiscoveredTest b = test("a.BTest", "two", TestKind.STANDARD, false);
        DiscoveredTest c = test("a.CTest", "three", TestKind.STANDARD, false);
        TestImpactReport r = report(List.of(a, b, c),
                List.of(impact(a, Recommendation.SELECTED), impact(b, Recommendation.OPTIONAL), impact(c, Recommendation.UNMAPPED)));
        List<SelectedTest> sel = SelectedTests.from(r, false);
        assertEquals(1, sel.size());
        assertEquals("a.ATest#one()", sel.get(0).testId());
    }

    @Test
    void optionalTestsJoinOnlyWhenAsked() {
        DiscoveredTest a = test("a.ATest", "one", TestKind.STANDARD, false);
        DiscoveredTest b = test("a.BTest", "two", TestKind.STANDARD, false);
        TestImpactReport r = report(List.of(a, b), List.of(impact(a, Recommendation.SELECTED), impact(b, Recommendation.OPTIONAL)));
        assertEquals(2, SelectedTests.from(r, true).size());
    }

    @Test
    void unmappedTestsAreNeverRunEvenWhenOptionalIsIncluded() {
        DiscoveredTest a = test("a.ATest", "one", TestKind.STANDARD, false);
        assertTrue(SelectedTests.from(report(List.of(a), List.of(impact(a, Recommendation.UNMAPPED))), true).isEmpty());
    }

    @Test
    void disabledAndUnknownTestsAreSkipped() {
        DiscoveredTest off = test("a.OffTest", "m", TestKind.STANDARD, true);
        DiscoveredTest ghost = test("a.Ghost", "m", TestKind.STANDARD, false);
        TestImpactReport r = report(List.of(off), List.of(impact(off, Recommendation.SELECTED), impact(ghost, Recommendation.SELECTED)));
        assertTrue(SelectedTests.from(r, false).isEmpty());
    }

    @Test
    void parameterizedKindsAreFlagged() {
        DiscoveredTest p = test("a.PTest", "m", TestKind.PARAMETERIZED, false);
        DiscoveredTest s = test("a.STest", "m", TestKind.STANDARD, false);
        List<SelectedTest> sel = SelectedTests.from(report(List.of(p, s),
                List.of(impact(p, Recommendation.SELECTED), impact(s, Recommendation.SELECTED))), false);
        assertTrue(sel.get(0).parameterized());
        assertFalse(sel.get(1).parameterized());
    }

    @Test
    void aPhaseFiveSelectionFlowsIntoAMavenPlan() throws Exception {
        Files.writeString(tree.resolve("pom.xml"), "<project/>");
        DiscoveredTest a = test("com.acme.OrderTest", "totals", TestKind.STANDARD, false);
        DiscoveredTest b = test("com.acme.OrderTest", "discount", TestKind.STANDARD, false);
        TestImpactReport r = report(List.of(a, b), List.of(impact(a, Recommendation.SELECTED), impact(b, Recommendation.SELECTED)));
        ExecutionPlan plan = new ExecutionPlanner(ExecutionSettings.offline("repoimpact/runner:1.0.0", "vol"))
                .plan(tree, SelectedTests.from(r, false));
        assertTrue(plan.ready());
        assertEquals("-Dtest=com.acme.OrderTest#totals+discount", plan.arguments().get(0));
        assertEquals(2, plan.tests().size());
    }
}
