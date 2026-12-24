package com.repoimpact.exec;

import com.repoimpact.exec.SurefireReportParser.CaseResult;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Matches what was selected with what the reports say, so "selected" and "executed" are never confused. Every selected test
 * ends in exactly one outcome; a test with no report is {@link TestOutcome#NOT_RUN}, never silently dropped or assumed passed.
 *
 * <p>Several report entries for one test (parameterized and repeated tests, retries) are combined: ERROR beats FAILED beats
 * PASSED beats SKIPPED.
 */
public final class ResultReconciler {

    /** One selected test with its outcome. */
    public record Entry(String testId, TestOutcome outcome, long durationMillis, String failureType,
                        String failureMessage, String failureExcerpt) {
    }

    /**
     * @param executed tests that ran to a pass, failure or error
     * @param notRun   selected but no report found
     * @param unselectedCases report entries that match no selected test (extra tests Surefire ran, or names that could
     *                        not be attributed)
     */
    public record Reconciled(List<Entry> entries, int selected, int executed, int passed, int failed, int errors,
                             int skipped, int notRun, int unselectedCases) {
        public boolean everySelectedTestRan() {
            return notRun == 0 && skipped == 0;
        }
    }

    private static final Pattern PARAMS = Pattern.compile("\\(.*\\)(\\[.*\\])?\\s*$");
    private static final Pattern INDEXED = Pattern.compile("^\\[.*\\].*$");

    private ResultReconciler() {
    }

    public static Reconciled reconcile(List<SelectedTest> selected, List<CaseResult> cases) {
        Map<String, SelectedTest> byKey = new HashMap<>();
        Map<String, List<SelectedTest>> parameterizedByClass = new HashMap<>();
        for (SelectedTest t : selected) {
            byKey.put(key(t.binaryClassName(), t.methodName()), t);
            if (t.parameterized()) {
                parameterizedByClass.computeIfAbsent(normalizeClass(t.binaryClassName()), k -> new ArrayList<>()).add(t);
            }
        }
        Map<String, Agg> aggregated = new LinkedHashMap<>();
        int unselected = 0;
        for (CaseResult c : cases) {
            SelectedTest match = byKey.get(key(c.className(), baseName(c.name())));
            if (match == null && INDEXED.matcher(c.name()).matches()) {
                List<SelectedTest> candidates = parameterizedByClass.get(normalizeClass(c.className()));
                if (candidates != null && candidates.size() == 1) {
                    match = candidates.get(0);
                }
            }
            if (match == null) {
                unselected++;
                continue;
            }
            aggregated.computeIfAbsent(match.testId(), k -> new Agg()).add(c);
        }
        List<Entry> entries = new ArrayList<>();
        int passed = 0, failed = 0, errors = 0, skipped = 0, notRun = 0;
        for (SelectedTest t : selected) {
            Agg a = aggregated.get(t.testId());
            if (a == null) {
                entries.add(new Entry(t.testId(), TestOutcome.NOT_RUN, 0, null, null, null));
                notRun++;
                continue;
            }
            entries.add(new Entry(t.testId(), a.outcome, a.millis, a.type, a.message, a.excerpt));
            switch (a.outcome) {
                case PASSED -> passed++;
                case FAILED -> failed++;
                case ERROR -> errors++;
                default -> skipped++;
            }
        }
        int executed = passed + failed + errors;
        return new Reconciled(List.copyOf(entries), selected.size(), executed, passed, failed, errors, skipped, notRun,
                unselected);
    }

    /** All selected tests marked NOT_RUN, for runs that never executed anything. */
    public static Reconciled none(List<SelectedTest> selected) {
        List<Entry> entries = selected.stream()
                .map(t -> new Entry(t.testId(), TestOutcome.NOT_RUN, 0, null, null, null)).toList();
        return new Reconciled(entries, selected.size(), 0, 0, 0, 0, 0, selected.size(), 0);
    }

    static String baseName(String reportName) {
        Matcher m = PARAMS.matcher(reportName);
        return m.find() ? reportName.substring(0, m.start()) : reportName;
    }

    private static String normalizeClass(String cls) {
        return cls.replace('$', '.');
    }

    private static String key(String cls, String method) {
        return normalizeClass(cls) + "#" + method;
    }

    private static final class Agg {
        TestOutcome outcome;
        long millis;
        String type;
        String message;
        String excerpt;

        void add(CaseResult c) {
            millis += c.durationMillis();
            if (outcome == null || rank(c.outcome()) > rank(outcome)) {
                outcome = c.outcome();
                type = c.failureType();
                message = c.failureMessage();
                excerpt = c.failureExcerpt();
            }
        }

        private static int rank(TestOutcome o) {
            return switch (o) {
                case ERROR -> 4;
                case FAILED -> 3;
                case PASSED -> 2;
                case SKIPPED -> 1;
                default -> 0;
            };
        }
    }
}
