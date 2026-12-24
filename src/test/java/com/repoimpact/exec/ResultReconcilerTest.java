package com.repoimpact.exec;

import com.repoimpact.exec.ResultReconciler.Reconciled;
import com.repoimpact.exec.SurefireReportParser.CaseResult;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResultReconcilerTest {

    private static SelectedTest t(String cls, String pkg, String method, boolean parameterized) {
        return new SelectedTest(cls + "#" + method + "()", cls, pkg, method, "src/test/java/x.java", parameterized);
    }

    private static CaseResult c(String cls, String name, TestOutcome o) {
        return new CaseResult(cls, name, o, 100, o == TestOutcome.FAILED ? "T" : null, o == TestOutcome.FAILED ? "msg" : null, null);
    }

    private static ResultReconciler.Entry entry(Reconciled r, String id) {
        return r.entries().stream().filter(e -> e.testId().equals(id)).findFirst().orElseThrow();
    }

    @Test
    void selectedAndExecutedAreKeptApart() {
        List<SelectedTest> sel = List.of(t("a.B", "a", "one", false), t("a.B", "a", "two", false), t("a.C", "a", "three", false));
        Reconciled r = ResultReconciler.reconcile(sel, List.of(c("a.B", "one", TestOutcome.PASSED), c("a.B", "two", TestOutcome.FAILED)));
        assertEquals(3, r.selected());
        assertEquals(2, r.executed());
        assertEquals(1, r.passed());
        assertEquals(1, r.failed());
        assertEquals(1, r.notRun());
        assertEquals(TestOutcome.NOT_RUN, entry(r, "a.C#three()").outcome());
        assertFalse(r.everySelectedTestRan());
        assertEquals("msg", entry(r, "a.B#two()").failureMessage());
    }

    @Test
    void noReportsMeansEverythingIsNotRunNeverPassed() {
        List<SelectedTest> sel = List.of(t("a.B", "a", "one", false));
        Reconciled r = ResultReconciler.reconcile(sel, List.of());
        assertEquals(0, r.passed());
        assertEquals(1, r.notRun());
        assertEquals(TestOutcome.NOT_RUN, r.entries().get(0).outcome());
        assertEquals(1, ResultReconciler.none(sel).notRun());
    }

    @Test
    void skippedTestsAreCountedAndTheRunIsNotCalledFullyExecuted() {
        Reconciled r = ResultReconciler.reconcile(List.of(t("a.B", "a", "one", false)),
                List.of(c("a.B", "one", TestOutcome.SKIPPED)));
        assertEquals(1, r.skipped());
        assertEquals(0, r.executed());
        assertFalse(r.everySelectedTestRan());
    }

    @Test
    void everyTestRanOnlyWhenEverySelectedTestPassedFailedOrErrored() {
        Reconciled r = ResultReconciler.reconcile(List.of(t("a.B", "a", "one", false)),
                List.of(c("a.B", "one", TestOutcome.PASSED)));
        assertTrue(r.everySelectedTestRan());
    }

    @Test
    void nestedClassesMatchWhetherDotOrDollarIsUsed() {
        SelectedTest nested = t("a.Outer.Inner", "a", "deep", false);
        assertEquals("a.Outer$Inner", nested.binaryClassName());
        Reconciled r = ResultReconciler.reconcile(List.of(nested), List.of(c("a.Outer$Inner", "deep", TestOutcome.PASSED)));
        assertEquals(1, r.passed());
    }

    @Test
    void parameterizedMethodSuffixesAreStripped() {
        Reconciled r = ResultReconciler.reconcile(List.of(t("a.B", "a", "sum", true)),
                List.of(c("a.B", "sum(int)[1]", TestOutcome.PASSED), c("a.B", "sum(int)[2]", TestOutcome.FAILED),
                        c("a.B", "sum(int)[3]", TestOutcome.PASSED)));
        assertEquals(1, r.failed(), "one failing invocation makes the test failed");
        assertEquals(0, r.passed());
        assertEquals(300L, r.entries().get(0).durationMillis());
    }

    @Test
    void indexOnlyNamesAreAttributedWhenTheClassHasExactlyOneParameterizedTest() {
        Reconciled one = ResultReconciler.reconcile(List.of(t("a.B", "a", "sum", true)),
                List.of(c("a.B", "[1] 5", TestOutcome.PASSED), c("a.B", "[2] 6", TestOutcome.PASSED)));
        assertEquals(1, one.passed());
        Reconciled two = ResultReconciler.reconcile(List.of(t("a.B", "a", "sum", true), t("a.B", "a", "mul", true)),
                List.of(c("a.B", "[1] 5", TestOutcome.PASSED)));
        assertEquals(2, two.notRun(), "ambiguous: nothing is attributed, so nothing is claimed to have run");
        assertEquals(1, two.unselectedCases());
    }

    @Test
    void errorBeatsFailureBeatsPassBeatsSkip() {
        List<SelectedTest> sel = List.of(t("a.B", "a", "m", true));
        assertEquals(TestOutcome.ERROR, ResultReconciler.reconcile(sel, List.of(c("a.B", "m(int)[1]", TestOutcome.FAILED),
                c("a.B", "m(int)[2]", TestOutcome.ERROR))).entries().get(0).outcome());
        assertEquals(TestOutcome.PASSED, ResultReconciler.reconcile(sel, List.of(c("a.B", "m(int)[1]", TestOutcome.SKIPPED),
                c("a.B", "m(int)[2]", TestOutcome.PASSED))).entries().get(0).outcome());
    }

    @Test
    void extraTestsSurefireRanAreCountedButNotReportedAsSelected() {
        Reconciled r = ResultReconciler.reconcile(List.of(t("a.B", "a", "one", false)),
                List.of(c("a.B", "one", TestOutcome.PASSED), c("a.Other", "surprise", TestOutcome.PASSED)));
        assertEquals(1, r.unselectedCases());
        assertEquals(1, r.entries().size());
    }

    @Test
    void sameMethodNameInDifferentClassesIsNotConfused() {
        List<SelectedTest> sel = List.of(t("a.B", "a", "m", false), t("a.C", "a", "m", false));
        Reconciled r = ResultReconciler.reconcile(sel, List.of(c("a.B", "m", TestOutcome.FAILED)));
        assertEquals(TestOutcome.FAILED, entry(r, "a.B#m()").outcome());
        assertEquals(TestOutcome.NOT_RUN, entry(r, "a.C#m()").outcome());
    }

    @Test
    void methodsOfADefaultPackageClassAreMatched() {
        SelectedTest top = t("Plain", "", "m", false);
        assertEquals("Plain", top.binaryClassName());
        assertEquals(1, ResultReconciler.reconcile(List.of(top), List.of(c("Plain", "m", TestOutcome.PASSED))).passed());
    }
}
