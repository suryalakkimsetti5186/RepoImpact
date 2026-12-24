package com.repoimpact.tia.eval;

import com.repoimpact.eval.Json;
import com.repoimpact.git.ChangeType;
import com.repoimpact.git.ChangedMethod;
import com.repoimpact.tia.DiscoveredTest;
import com.repoimpact.tia.SelectionMode;
import com.repoimpact.tia.TestConfidence;
import com.repoimpact.tia.TestImpact;
import com.repoimpact.tia.TestImpactAnalyzer;
import com.repoimpact.tia.TestImpactReport;
import com.repoimpact.tia.TestSelector;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Phase 5 evaluation. For each scenario project the tests are really run under a tracer; a test is in the ground
 * truth for a change when it enters one of the changed methods. RepoImpact's prediction is then compared with it.
 *
 * <p>Ground truth is an execution trace of one run, so it is exact for that run but cannot see paths the test
 * does not take. Static analysis follows every branch, so extra selections that are not in the trace are counted
 * as false positives here even when the call is possible in other runs. The report says so.
 */
public final class TiaEvaluator {

    /** One scenario: a change and what happened. */
    public record ScenarioResult(String project, String name, int totalTests, int truth,
                                 Counts selective, Counts conservative, int incorrectHigh, int incorrectMedium,
                                 int unmapped, long millis) {
    }

    /** Confusion counts for one selection mode. */
    public record Counts(int selected, int truePositive, int falsePositive, int falseNegative, double reduction) {
        public double precision() {
            return selected == 0 ? Double.NaN : (double) truePositive / selected;
        }

        public double recall() {
            int t = truePositive + falseNegative;
            return t == 0 ? Double.NaN : (double) truePositive / t;
        }
    }

    public record Evaluation(List<ScenarioResult> scenarios, List<String> problems) {
    }

    public Evaluation evaluate(Path scenariosDir) throws Exception {
        List<ScenarioResult> results = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        List<Path> projects;
        try (Stream<Path> s = Files.list(scenariosDir)) {
            projects = s.filter(p -> Files.exists(p.resolve("scenarios.json"))).sorted().toList();
        }
        for (Path project : projects) {
            evaluateProject(project, scenariosDir.getParent(), results, problems);
        }
        return new Evaluation(results, problems);
    }

    private void evaluateProject(Path project, Path tiaDir, List<ScenarioResult> results, List<String> problems)
            throws Exception {
        String name = project.getFileName().toString();
        Path work = Files.createTempDirectory("tia-eval-" + name);
        try {
            Path sources = work.resolve("src");
            copy(project.resolve("src"), sources);
            Path classes = work.resolve("classes");
            compile(sources, tiaDir, classes);
            Set<String> production = classNames(sources.resolve("main/java"));

            // ground truth: production methods entered by each test, traced once per project
            TestImpactReport probe = new TestImpactAnalyzer().analyze(sources, List.of(), List.of());
            Map<String, Set<String>> traced = new LinkedHashMap<>();
            for (DiscoveredTest t : probe.tests()) {
                if (t.disabled()) {
                    continue;
                }
                TestTracer.Trace trace = TestTracer.trace(classes, production, t.className(), t.methodName());
                if (trace.error() != null) {
                    problems.add(name + ": " + t.testId() + " failed while tracing: " + trace.error());
                }
                traced.put(t.testId(), trace.methods());
            }

            List<Object> specs = Json.array(Json.parse(Files.readString(project.resolve("scenarios.json"))));
            for (Object o : specs) {
                Map<String, Object> spec = Json.object(o);
                List<ChangedMethod> changes = new ArrayList<>();
                for (Object c : Json.array(spec.get("changes"))) {
                    Map<String, Object> change = Json.object(c);
                    String id = (String) change.get("method");
                    String cls = id.substring(0, id.indexOf('#'));
                    changes.add(new ChangedMethod(id, cls, cls.replace('.', '/') + ".java",
                            ChangeType.valueOf((String) change.get("type")), 1, 1));
                }
                results.add(score(name, (String) spec.get("name"), sources, changes, traced, problems));
            }
        } finally {
            delete(work);
        }
    }

    private ScenarioResult score(String project, String scenario, Path sources, List<ChangedMethod> changes,
                                 Map<String, Set<String>> traced, List<String> problems) throws IOException {
        long start = System.nanoTime();
        TestImpactReport report = new TestImpactAnalyzer().analyze(sources, changes, List.of());
        long millis = (System.nanoTime() - start) / 1_000_000;

        Set<String> changedIds = changes.stream().map(ChangedMethod::methodId).collect(Collectors.toSet());
        Set<String> truth = new TreeSet<>();
        for (Map.Entry<String, Set<String>> e : traced.entrySet()) {
            if (e.getValue().stream().anyMatch(changedIds::contains)) {
                truth.add(e.getKey());
            }
        }
        for (String id : changedIds) {
            boolean known = traced.values().stream().anyMatch(m -> m.contains(id));
            if (!known) {
                // not an error: nothing executes it. The scenario is still valid (truth is empty).
                continue;
            }
        }
        int total = traced.size();
        Counts selective = counts(report, SelectionMode.SELECTIVE, truth, total);
        Counts conservative = counts(report, SelectionMode.CONSERVATIVE, truth, total);
        int wrongHigh = 0;
        int wrongMedium = 0;
        for (TestImpact i : report.impacts()) {
            if (!truth.contains(i.testId())) {
                if (i.confidence() == TestConfidence.HIGH) {
                    wrongHigh++;
                } else if (i.confidence() == TestConfidence.MEDIUM) {
                    wrongMedium++;
                }
            }
        }
        return new ScenarioResult(project, scenario, total, truth.size(), selective, conservative, wrongHigh,
                wrongMedium, report.summary().unmapped(), millis);
    }

    private static Counts counts(TestImpactReport report, SelectionMode mode, Set<String> truth, int total) {
        Set<String> selected = TestSelector.select(report.impacts(), mode).stream().map(TestImpact::testId)
                .collect(Collectors.toCollection(TreeSet::new));
        int tp = (int) selected.stream().filter(truth::contains).count();
        int fp = selected.size() - tp;
        int fn = truth.size() - tp;
        double reduction = total == 0 ? 0 : 1.0 - (double) selected.size() / total;
        return new Counts(selected.size(), tp, fp, fn, reduction);
    }

    // ---- compiling -------------------------------------------------------------------------------------------

    private static void compile(Path sources, Path tiaDir, Path out) throws IOException {
        Files.createDirectories(out);
        List<String> args = new ArrayList<>(List.of("-d", out.toString(), "-proc:none", "-nowarn", "-g"));
        List<Path> files = new ArrayList<>();
        for (Path root : List.of(sources, tiaDir.resolve("stubs"), tiaDir.resolve("runner"))) {
            try (Stream<Path> s = Files.walk(root)) {
                s.filter(p -> p.toString().endsWith(".java")).forEach(files::add);
            }
        }
        files.forEach(f -> args.add(f.toString()));
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        if (javac == null) {
            throw new IllegalStateException("A JDK is required: the evaluation compiles the scenario projects");
        }
        if (javac.run(null, null, null, args.toArray(String[]::new)) != 0) {
            throw new IllegalStateException("scenario project does not compile: " + sources);
        }
    }

    private static Set<String> classNames(Path mainJava) throws IOException {
        Set<String> names = new TreeSet<>();
        try (Stream<Path> s = Files.walk(mainJava)) {
            for (Path p : s.filter(f -> f.toString().endsWith(".java")).toList()) {
                String rel = mainJava.relativize(p).toString().replace('\\', '/');
                names.add(rel.substring(0, rel.length() - 5).replace('/', '.'));
            }
        }
        return names;
    }

    private static void copy(Path from, Path to) throws IOException {
        try (Stream<Path> s = Files.walk(from)) {
            for (Path p : s.toList()) {
                Path target = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(target);
                } else {
                    Files.createDirectories(target.getParent());
                    Files.copy(p, target);
                }
            }
        }
    }

    private static void delete(Path dir) throws IOException {
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

    // ---- reporting -------------------------------------------------------------------------------------------

    public static Map<String, Object> totals(List<ScenarioResult> rs, boolean selective) {
        int sel = 0, tp = 0, fp = 0, fn = 0, tests = 0;
        double reduction = 0;
        int n = 0;
        for (ScenarioResult r : rs) {
            Counts c = selective ? r.selective() : r.conservative();
            sel += c.selected();
            tp += c.truePositive();
            fp += c.falsePositive();
            fn += c.falseNegative();
            reduction += c.reduction();
            tests += r.totalTests();
            n++;
        }
        double precision = sel == 0 ? Double.NaN : (double) tp / sel;
        double recall = (tp + fn) == 0 ? Double.NaN : (double) tp / (tp + fn);
        double f1 = Double.isNaN(precision) || Double.isNaN(recall) || precision + recall == 0
                ? Double.NaN : 2 * precision * recall / (precision + recall);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("selected", sel);
        m.put("truePositive", tp);
        m.put("falsePositive", fp);
        m.put("falseNegative", fn);
        m.put("precision", precision);
        m.put("recall", recall);
        m.put("f1", f1);
        m.put("meanReduction", n == 0 ? Double.NaN : reduction / n);
        return m;
    }

    public static String markdown(Evaluation e) {
        StringBuilder sb = new StringBuilder();
        sb.append("| Project | Scenario | Tests | Truth | Selective sel/TP/FP/FN | Conservative sel/TP/FP/FN | Wrong HIGH | Wrong MEDIUM | ms |\n");
        sb.append("|---|---|---|---|---|---|---|---|---|\n");
        for (ScenarioResult r : e.scenarios()) {
            sb.append("| ").append(r.project()).append(" | ").append(r.name()).append(" | ").append(r.totalTests())
                    .append(" | ").append(r.truth()).append(" | ").append(cell(r.selective())).append(" | ")
                    .append(cell(r.conservative())).append(" | ").append(r.incorrectHigh()).append(" | ")
                    .append(r.incorrectMedium()).append(" | ").append(r.millis()).append(" |\n");
        }
        for (boolean selective : new boolean[]{true, false}) {
            Map<String, Object> t = totals(e.scenarios(), selective);
            sb.append("\n**").append(selective ? "Selective" : "Conservative").append("** precision ")
                    .append(pct(t.get("precision"))).append(", recall ").append(pct(t.get("recall")))
                    .append(", F1 ").append(pct(t.get("f1"))).append(", mean reduction ")
                    .append(pct(t.get("meanReduction"))).append(" (").append(t.get("truePositive")).append(" TP, ")
                    .append(t.get("falsePositive")).append(" FP, ").append(t.get("falseNegative")).append(" FN)\n");
        }
        return sb.toString();
    }

    private static String cell(Counts c) {
        return c.selected() + "/" + c.truePositive() + "/" + c.falsePositive() + "/" + c.falseNegative();
    }

    private static String pct(Object d) {
        double v = (Double) d;
        return Double.isNaN(v) ? "n/a" : String.format(java.util.Locale.ROOT, "%.1f%%", v * 100);
    }

    /** {@code java ... com.repoimpact.tia.eval.TiaEvaluator evaluation/tia} prints the table. */
    public static void main(String[] args) throws Exception {
        Path tia = Path.of(args.length > 0 ? args[0] : "evaluation/tia");
        Evaluation e = new TiaEvaluator().evaluate(tia.resolve("scenarios"));
        System.out.println(markdown(e));
        e.problems().forEach(p -> System.out.println("PROBLEM: " + p));
    }
}
