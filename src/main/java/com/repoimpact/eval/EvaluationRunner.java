package com.repoimpact.eval;

import com.repoimpact.analysis.AnalysisResult;
import com.repoimpact.analysis.JavaRepoAnalyzer;
import com.repoimpact.git.ChangeDetector;
import com.repoimpact.git.ChangedMethod;
import com.repoimpact.git.Git;
import com.repoimpact.git.MethodChange;
import com.repoimpact.git.MethodChangeClassifier;
import com.repoimpact.git.MethodChangeType;
import com.repoimpact.impact.CommitImpact;
import com.repoimpact.impact.CommitImpactService;
import com.repoimpact.impact.ImpactedMethod;
import com.repoimpact.model.AnalysisContextType;
import com.repoimpact.model.CallEdge;
import com.repoimpact.model.Confidence;
import com.repoimpact.model.EdgeKind;
import com.repoimpact.model.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Measures RepoImpact against ground truth, one category at a time.
 *
 * <p>Two kinds of dataset:
 * <ul>
 *   <li><b>scenarios</b> ({@code datasets/<name>/head} and optionally {@code base}, with
 *       {@code expected/<name>.json}): small programs whose expected dependencies, changed methods and
 *       affected methods were written by hand and cross-checked against the compiler;</li>
 *   <li><b>real repositories</b> (listed in {@code datasets/manifest.json}, cloned by
 *       {@code fetch-datasets.sh}): ground truth for call links and method ids comes from the Java
 *       compiler, not from a hand-written list.</li>
 * </ul>
 *
 * <p>Categories are never merged into one accuracy number:
 * <ul>
 *   <li>{@code methodIdentification}: analyzer's method ids vs the compiler's own ids</li>
 *   <li>{@code dependencyGraph}: every reported call link vs every possible run-time target</li>
 *   <li>{@code confirmedEdges}: CONFIRMED links vs the exact target of each call</li>
 *   <li>{@code inferredEdges}: INFERRED links vs the targets reached only by overriding/implementing methods</li>
 *   <li>{@code unknownEdges}: UNKNOWN links; not scored for recall, shows how many are real links</li>
 * </ul>
 * Reconciliation: expected(confirmed) + expected(inferred) = expected(dependencyGraph), and
 * predicted(confirmed) + predicted(inferred) + predicted(unknown) = predicted(dependencyGraph).
 * <ul>
 *   <li>{@code changedMethodDetection}: detected added/modified/deleted methods vs expected (id and type)</li>
 *   <li>{@code affectedMethodPrediction}: impacted methods vs expected</li>
 *   <li>{@code methodClassification}: rename/modify classification vs expected (id and type)</li>
 * </ul>
 */
public final class EvaluationRunner {

    private static final Logger log = LoggerFactory.getLogger(EvaluationRunner.class);

    public static final String MANUAL = "manual";
    public static final String COMPILER = "compiler";

    /**
     * One scored comparison.
     *
     * @param unresolved links the analyzer reported without being able to pin down one exact target
     *                   (UNKNOWN edges), where that applies; otherwise 0
     */
    public record Category(String name, int expected, int predicted, int truePositives, int unresolved, String note) {

        public int falsePositives() {
            return predicted - truePositives;
        }

        public int falseNegatives() {
            return expected < 0 ? 0 : expected - truePositives;
        }

        public double precision() {
            return predicted == 0 ? Double.NaN : (double) truePositives / predicted;
        }

        public double recall() {
            return expected <= 0 ? Double.NaN : (double) truePositives / expected;
        }

        public double f1() {
            double p = precision();
            double r = recall();
            return Double.isNaN(p) || Double.isNaN(r) || p + r == 0 ? Double.NaN : 2 * p * r / (p + r);
        }

        static Category of(String name, Set<String> predicted, Set<String> expected, int unresolved, String note) {
            Set<String> hit = new LinkedHashSet<>(predicted);
            hit.retainAll(expected);
            return new Category(name, expected.size(), predicted.size(), hit.size(), unresolved, note);
        }
    }

    /** Everything measured for one dataset. */
    public record DatasetResult(String name, String type, String groundTruthKind, String groundTruth,
                                int files, int methods, int callEdges, AnalysisResult.Stats solver,
                                long analysisMs, long oracleMs, long totalMs,
                                List<Category> categories, List<String> notes) {
    }

    public record Report(String generatedAt, String java, long totalMs, List<DatasetResult> datasets,
                         List<Map<String, Object>> summary) {
    }

    private final boolean useSolver;

    public EvaluationRunner(boolean useSolver) {
        this.useSolver = useSolver;
    }

    // ---- driver -----------------------------------------------------------------------

    public Report run(Path evaluationDir, Path reposDir, Set<String> only) throws IOException {
        long start = System.nanoTime();
        List<DatasetResult> results = new ArrayList<>();

        Path expectedDir = evaluationDir.resolve("expected");
        List<Path> expectedFiles;
        try (Stream<Path> files = Files.list(expectedDir)) {
            expectedFiles = files.filter(p -> p.toString().endsWith(".json")).sorted().toList();
        }
        Map<String, Map<String, Object>> manifest = readManifest(evaluationDir);
        for (Path file : expectedFiles) {
            Map<String, Object> spec = Json.object(Json.parse(Files.readString(file)));
            String name = (String) spec.get("name");
            if (!only.isEmpty() && !only.contains(name)) {
                continue;
            }
            try {
                if ("scenario".equals(spec.get("type"))) {
                    results.add(runScenario(evaluationDir, name, spec));
                } else {
                    DatasetResult r = runRealRepository(evaluationDir, reposDir, name, spec, manifest.get(name));
                    if (r != null) {
                        results.add(r);
                    }
                }
            } catch (IOException | RuntimeException e) {
                log.error("dataset {} failed: {}", name, e.toString());
                results.add(new DatasetResult(name, String.valueOf(spec.get("type")), "n/a", "n/a", 0, 0, 0,
                        new AnalysisResult.Stats(0, 0, 0, 0), 0, 0, 0, List.of(), List.of("FAILED: " + e)));
            }
        }
        long totalMs = (System.nanoTime() - start) / 1_000_000;
        return new Report(LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME),
                System.getProperty("java.version"), totalMs, results, summarize(results));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, Object>> readManifest(Path evaluationDir) throws IOException {
        Path file = evaluationDir.resolve("datasets/manifest.json");
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        if (Files.exists(file)) {
            for (Object o : Json.array(Json.object(Json.parse(Files.readString(file))).get("repositories"))) {
                Map<String, Object> repo = Json.object(o);
                out.put((String) repo.get("name"), repo);
            }
        }
        return out;
    }

    // ---- scenarios ---------------------------------------------------------------------

    private DatasetResult runScenario(Path evaluationDir, String name, Map<String, Object> spec) throws IOException {
        long start = System.nanoTime();
        Path head = evaluationDir.resolve("datasets").resolve(name).resolve("head");
        Path base = evaluationDir.resolve("datasets").resolve(name).resolve("base");
        List<Category> categories = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        log.info("scenario {}", name);

        long analysisStart = System.nanoTime();
        AnalysisResult analysis = new JavaRepoAnalyzer(useSolver).analyze(head);
        long analysisMs = (System.nanoTime() - analysisStart) / 1_000_000;
        analysis.warnings().forEach(w -> notes.add("analyzer warning: " + w));

        long oracleStart = System.nanoTime();
        JavacOracle.Result oracle = JavacOracle.analyze(head);
        long oracleMs = (System.nanoTime() - oracleStart) / 1_000_000;
        if (!oracle.compilerErrors().isEmpty()) {
            notes.add("compiler reported " + oracle.compilerErrors().size() + " errors: " + oracle.compilerErrors().get(0));
        }
        categories.add(methodIdentification(analysis, oracle));

        if (spec.get("edges") != null) {
            Set<String> exact = new LinkedHashSet<>();
            Set<String> possible = new LinkedHashSet<>();
            for (Object o : Json.array(spec.get("edges"))) {
                Map<String, Object> e = Json.object(o);
                String link = e.get("caller") + " -> " + e.get("callee");
                possible.add(link);
                if ("exact".equals(e.get("kind"))) {
                    exact.add(link);
                }
            }
            categories.addAll(edgeCategories(analysis, exact, possible, notes));
        }

        if (spec.get("changedMethods") != null && Files.isDirectory(base)) {
            evaluateChanges(base, head, spec, categories, notes);
        }
        long totalMs = (System.nanoTime() - start) / 1_000_000;
        return new DatasetResult(name, "scenario", MANUAL, String.valueOf(spec.get("groundTruth")),
                analysis.filesParsed(), analysis.methods().size(), countCalls(analysis), analysis.stats(),
                analysisMs, oracleMs, totalMs, categories, notes);
    }

    private void evaluateChanges(Path base, Path head, Map<String, Object> spec, List<Category> categories,
                                 List<String> notes) throws IOException {
        Path repo = Files.createTempDirectory("repoimpact-eval-");
        try {
            Git.run(repo, List.of("init", "-q"));
            Git.run(repo, List.of("config", "user.email", "eval@example.com"));
            Git.run(repo, List.of("config", "user.name", "Evaluation"));
            Git.run(repo, List.of("config", "commit.gpgsign", "false"));
            copyTree(base, repo);
            Git.run(repo, List.of("add", "-A"));
            Git.run(repo, List.of("commit", "-q", "-m", "base"));
            String baseRev = Git.run(repo, List.of("rev-parse", "HEAD")).strip();
            clearWorkingTree(repo);
            copyTree(head, repo);
            Git.run(repo, List.of("add", "-A"));
            Git.run(repo, List.of("commit", "-q", "-m", "head"));
            String headRev = Git.run(repo, List.of("rev-parse", "HEAD")).strip();

            Map<String, String> expectedChanges = stringMap(spec.get("changedMethods"));
            Map<String, String> detected = new ChangeDetector().detect(repo, baseRev, headRev).methods().stream()
                    .collect(Collectors.toMap(ChangedMethod::methodId, m -> m.type().name(), (a, b) -> a, LinkedHashMap::new));
            categories.add(typedCategory("changedMethodDetection", detected, expectedChanges, "id and change type must both match"));

            CommitImpact impact = new CommitImpactService().analyze(repo, baseRev, headRev);
            Set<String> predictedAffected = impact.impacted().stream().map(ImpactedMethod::methodId)
                    .collect(Collectors.toCollection(TreeSet::new));
            Set<String> expectedAffected = new TreeSet<>();
            for (Object o : Json.array(spec.get("affectedMethods"))) {
                expectedAffected.add((String) o);
            }
            categories.add(Category.of("affectedMethodPrediction", predictedAffected, expectedAffected, 0,
                    "methods that may be affected but were not changed themselves"));

            if (spec.get("methodChanges") != null) {
                Map<String, String> classified = new LinkedHashMap<>();
                for (MethodChange c : new MethodChangeClassifier().classify(repo, baseRev, headRev).changes()) {
                    if (c.type() != MethodChangeType.UNCHANGED && c.type() != MethodChangeType.ADDED
                            && c.type() != MethodChangeType.DELETED) {
                        classified.put(c.currentId(), c.type().name());
                    }
                }
                categories.add(typedCategory("methodClassification", classified, stringMap(spec.get("methodChanges")),
                        "renamed and modified methods; plain additions and deletions are scored under changedMethodDetection"));
            }
        } finally {
            deleteTree(repo);
        }
    }

    private static Category typedCategory(String name, Map<String, String> predicted, Map<String, String> expected, String note) {
        int hit = 0;
        for (Map.Entry<String, String> e : predicted.entrySet()) {
            if (e.getValue().equals(expected.get(e.getKey()))) {
                hit++;
            }
        }
        return new Category(name, expected.size(), predicted.size(), hit, 0, note);
    }

    private static Map<String, String> stringMap(Object json) {
        Map<String, String> out = new LinkedHashMap<>();
        Json.object(json).forEach((k, v) -> out.put(k, (String) v));
        return out;
    }

    // ---- real repositories ----------------------------------------------------------------

    private DatasetResult runRealRepository(Path evaluationDir, Path reposDir, String name, Map<String, Object> spec,
                                            Map<String, Object> manifestEntry) throws IOException {
        if (manifestEntry == null) {
            log.warn("{} is not in datasets/manifest.json; skipped", name);
            return null;
        }
        Path checkout = reposDir.resolve(name);
        if (!Files.isDirectory(checkout)) {
            log.warn("{} is not cloned in {} (run evaluation/fetch-datasets.sh); skipped", name, reposDir);
            return null;
        }
        long start = System.nanoTime();
        log.info("repository {}", name);
        List<String> notes = new ArrayList<>();
        Path work = Files.createTempDirectory("repoimpact-eval-" + name + "-");
        try {
            copyTree(checkout.resolve((String) manifestEntry.get("sourceRoot")), work);
            if (manifestEntry.get("stubs") != null) {
                copyTree(evaluationDir.resolve((String) manifestEntry.get("stubs")), work);
                notes.add("compiler-only stand-ins added for build-generated or annotation classes (" + manifestEntry.get("stubs") + ")");
            }
            long analysisStart = System.nanoTime();
            AnalysisResult analysis = new JavaRepoAnalyzer(useSolver).analyze(work);
            long analysisMs = (System.nanoTime() - analysisStart) / 1_000_000;
            analysis.warnings().forEach(w -> notes.add("analyzer warning: " + w));

            long oracleStart = System.nanoTime();
            JavacOracle.Result oracle = JavacOracle.analyze(work);
            long oracleMs = (System.nanoTime() - oracleStart) / 1_000_000;
            if (!oracle.compilerErrors().isEmpty()) {
                notes.add("WARNING: the compiler reported " + oracle.compilerErrors().size()
                        + " errors, so ground truth may be incomplete; first: " + oracle.compilerErrors().get(0));
            }

            List<Category> categories = new ArrayList<>();
            categories.add(methodIdentification(analysis, oracle));
            AccuracyEvaluator.Truth truth = AccuracyEvaluator.truth(analysis, oracle);
            categories.addAll(edgeCategories(analysis, truth.exact(), truth.possible(), notes));
            if (truth.untracked() > 0) {
                notes.add(truth.untracked() + " real links were left out because one end is not a tracked method"
                        + " (for example enum constant bodies and record compact constructors)");
            }
            writeDetails(name, analysis, truth);
            long totalMs = (System.nanoTime() - start) / 1_000_000;
            return new DatasetResult(name, "real", COMPILER, String.valueOf(spec.get("groundTruth")),
                    analysis.filesParsed(), analysis.methods().size(), countCalls(analysis), analysis.stats(),
                    analysisMs, oracleMs, totalMs, categories, notes);
        } finally {
            deleteTree(work);
        }
    }

    /** When set (--details), the real links that were missed or invented are written to files for diagnosis. */
    private static Path detailsDir;

    private static void writeDetails(String name, AnalysisResult analysis, AccuracyEvaluator.Truth truth) throws IOException {
        if (detailsDir == null) {
            return;
        }
        Files.createDirectories(detailsDir);
        Map<String, String> reported = new TreeMap<>();
        for (var e : analysis.edges()) {
            if (e.kind() == com.repoimpact.model.EdgeKind.CALL) {
                reported.merge(e.callerId() + " -> " + e.calleeId(), e.confidence().name(), (a, b) -> a + "/" + b);
            }
        }
        List<String> missing = new ArrayList<>();
        for (String link : new TreeSet<>(truth.possible())) {
            if (!reported.containsKey(link)) {
                missing.add(link + (truth.exact().contains(link) ? "   [exact]" : "   [dispatch-only]"));
            }
        }
        List<String> extra = new ArrayList<>();
        List<String> relabelled = new ArrayList<>();
        for (var e : reported.entrySet()) {
            if (!truth.possible().contains(e.getKey())) {
                extra.add(e.getKey() + "   [" + e.getValue() + "]");
            } else if (truth.exact().contains(e.getKey()) && !e.getValue().equals("CONFIRMED")) {
                relabelled.add(e.getKey() + "   [" + e.getValue() + "]");
            }
        }
        var st = analysis.stats();
        List<String> header = List.of("# " + name + ": solverResolved=" + st.solverResolved() + " external=" + st.external()
                + " untracked=" + st.untracked() + " fellBack=" + st.solverFailed());
        Files.write(detailsDir.resolve(name + "-missing.txt"), concat(header, missing), StandardCharsets.UTF_8);
        Files.write(detailsDir.resolve(name + "-extra.txt"), concat(header, extra), StandardCharsets.UTF_8);
        Files.write(detailsDir.resolve(name + "-exact-but-not-confirmed.txt"), concat(header, relabelled), StandardCharsets.UTF_8);
    }

    private static List<String> concat(List<String> a, List<String> b) {
        List<String> out = new ArrayList<>(a);
        out.addAll(b);
        return out;
    }

    // ---- categories shared by both kinds -----------------------------------------------------

    private static int countCalls(AnalysisResult a) {
        return (int) a.edges().stream().filter(e -> e.kind() == EdgeKind.CALL).count();
    }

    /** The analyzer's ids for named-class methods and constructors against the compiler's own ids. */
    private static Category methodIdentification(AnalysisResult analysis, JavacOracle.Result oracle) {
        Set<String> predicted = analysis.methods().stream()
                .filter(m -> m.context() == AnalysisContextType.METHOD || m.context() == AnalysisContextType.CONSTRUCTOR)
                .filter(m -> m.className().indexOf('$') < 0) // anonymous and local classes have no compiler-side canonical name
                .map(MethodNode::id)
                .collect(Collectors.toCollection(TreeSet::new));
        return Category.of("methodIdentification", predicted, new TreeSet<>(oracle.methodIds()), 0,
                "ids built from source text vs ids built from the compiler's types; anonymous and local classes excluded");
    }

    private static List<Category> edgeCategories(AnalysisResult analysis, Set<String> exact, Set<String> possible,
                                                 List<String> notes) {
        List<CallEdge> calls = analysis.edges().stream().filter(e -> e.kind() == EdgeKind.CALL).toList();
        Set<String> confirmed = links(calls, Confidence.CONFIRMED);
        Set<String> inferred = links(calls, Confidence.INFERRED);
        Set<String> unknown = links(calls, Confidence.UNKNOWN);
        Set<String> all = links(calls, Confidence.values());

        // Mutually exclusive partition so the categories add up:
        //   expected: exact targets + dispatch-only targets = every possible link
        //   predicted: CONFIRMED + INFERRED + UNKNOWN = every reported call link
        Set<String> dispatchOnly = new TreeSet<>(possible);
        dispatchOnly.removeAll(exact);

        Set<String> unknownReal = new TreeSet<>(unknown);
        unknownReal.retainAll(possible);

        if (analysis.stats().solverFailed() > 0) {
            notes.add(analysis.stats().solverFailed() + " calls could not be resolved by the symbol solver and used the fallback");
        }
        return List.of(
                Category.of("dependencyGraph", all, possible, unknown.size(),
                        "every reported call link vs every possible run-time target (= confirmedEdges + inferredEdges + unknown, see below)"),
                Category.of("confirmedEdges", confirmed, exact, 0,
                        "CONFIRMED links vs the exact target of each call"),
                Category.of("inferredEdges", inferred, dispatchOnly, 0,
                        "INFERRED links vs the targets reached only through overriding/implementing methods; an exact target reported as INFERRED counts as a false positive here and a missed link under confirmedEdges"),
                new Category("unknownEdges", -1, unknown.size(), unknownReal.size(), unknown.size(),
                        "UNKNOWN links are not scored for recall; 'truePositives' is how many of them are real links"));
    }

    private static Set<String> links(List<CallEdge> edges, Confidence... levels) {
        Set<Confidence> wanted = Set.of(levels);
        Set<String> out = new TreeSet<>();
        for (CallEdge e : edges) {
            if (wanted.contains(e.confidence())) {
                out.add(e.callerId() + " -> " + e.calleeId());
            }
        }
        return out;
    }

    // ---- summaries and output ----------------------------------------------------------------------

    /** Totals per category, kept apart for hand-verified scenarios and compiler-verified repositories. */
    private static List<Map<String, Object>> summarize(List<DatasetResult> results) {
        Map<String, int[]> sums = new LinkedHashMap<>();
        for (String kind : List.of(MANUAL, COMPILER)) {
            for (DatasetResult d : results) {
                if (!d.groundTruthKind().equals(kind)) {
                    continue;
                }
                for (Category c : d.categories()) {
                    int[] s = sums.computeIfAbsent(kind + "|" + c.name(), k -> new int[6]);
                    s[0] += Math.max(c.expected(), 0);
                    if (c.expected() < 0) {
                        s[5] = -1;
                    }
                    s[1] += c.predicted();
                    s[2] += c.truePositives();
                    s[3] += c.unresolved();
                    s[4]++;
                }
            }
        }
        List<Map<String, Object>> out = new ArrayList<>();
        sums.forEach((key, s) -> {
            String[] parts = key.split("\\|");
            Category c = new Category(parts[1], s[5] < 0 ? -1 : s[0], s[1], s[2], s[3], "");
            Map<String, Object> row = categoryMap(c);
            row.remove("note");
            Map<String, Object> full = new LinkedHashMap<>();
            full.put("groundTruth", parts[0]);
            full.put("datasets", s[4]);
            full.putAll(row);
            out.add(full);
        });
        return out;
    }

    private static Map<String, Object> categoryMap(Category c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("category", c.name());
        m.put("expected", c.expected());
        m.put("predicted", c.predicted());
        m.put("truePositives", c.truePositives());
        m.put("falsePositives", c.falsePositives());
        m.put("falseNegatives", c.falseNegatives());
        m.put("precision", c.precision());
        m.put("recall", c.recall());
        m.put("f1", c.f1());
        m.put("unresolved", c.unresolved());
        m.put("note", c.note());
        return m;
    }

    public static String toJson(Report r) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("generatedAt", r.generatedAt());
        root.put("java", r.java());
        root.put("totalMs", r.totalMs());
        List<Object> datasets = new ArrayList<>();
        for (DatasetResult d : r.datasets()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", d.name());
            m.put("type", d.type());
            m.put("groundTruthKind", d.groundTruthKind());
            m.put("groundTruth", d.groundTruth());
            m.put("files", d.files());
            m.put("methods", d.methods());
            m.put("callEdges", d.callEdges());
            Map<String, Object> solver = new LinkedHashMap<>();
            solver.put("resolvedBySolver", d.solver().solverResolved());
            solver.put("externalCalls", d.solver().external());
            solver.put("untrackedTargets", d.solver().untracked());
            solver.put("fellBackToHeuristic", d.solver().solverFailed());
            m.put("solver", solver);
            m.put("analysisMs", d.analysisMs());
            m.put("oracleMs", d.oracleMs());
            m.put("totalMs", d.totalMs());
            m.put("categories", d.categories().stream().map(EvaluationRunner::categoryMap).collect(Collectors.toList()));
            m.put("notes", d.notes());
            datasets.add(m);
        }
        root.put("datasets", datasets);
        root.put("summary", r.summary());
        return Json.write(root);
    }

    public static String toCsv(Report r) {
        StringBuilder sb = new StringBuilder(
                "dataset,groundTruth,category,expected,predicted,truePositives,falsePositives,falseNegatives,precision,recall,f1,unresolved,datasetMs\n");
        for (DatasetResult d : r.datasets()) {
            for (Category c : d.categories()) {
                sb.append(String.join(",", d.name(), d.groundTruthKind(), c.name(),
                        c.expected() < 0 ? "" : String.valueOf(c.expected()), String.valueOf(c.predicted()), String.valueOf(c.truePositives()),
                        String.valueOf(c.falsePositives()), String.valueOf(c.falseNegatives()),
                        num(c.precision()), num(c.recall()), num(c.f1()), String.valueOf(c.unresolved()),
                        String.valueOf(d.totalMs()))).append('\n');
            }
        }
        for (Map<String, Object> s : r.summary()) {
            sb.append(String.join(",", "ALL (" + s.get("datasets") + ")", String.valueOf(s.get("groundTruth")),
                    String.valueOf(s.get("category")), ((Integer) s.get("expected")) < 0 ? "" : String.valueOf(s.get("expected")), String.valueOf(s.get("predicted")),
                    String.valueOf(s.get("truePositives")), String.valueOf(s.get("falsePositives")),
                    String.valueOf(s.get("falseNegatives")), num((Double) s.get("precision")), num((Double) s.get("recall")),
                    num((Double) s.get("f1")), String.valueOf(s.get("unresolved")), "")).append('\n');
        }
        return sb.toString();
    }

    private static String num(double v) {
        return Double.isNaN(v) ? "" : String.format(java.util.Locale.ROOT, "%.4f", v);
    }

    public static String toText(Report r) {
        StringBuilder sb = new StringBuilder();
        for (DatasetResult d : r.datasets()) {
            sb.append(String.format("%n== %s (%s ground truth: %s) - %d files, %d methods, %d call links, analysis %d ms, compiler %d ms%n",
                    d.name(), d.type(), d.groundTruthKind(), d.files(), d.methods(), d.callEdges(), d.analysisMs(), d.oracleMs()));
            sb.append(table(d.categories()));
            d.notes().forEach(n -> sb.append("   note: ").append(n).append('\n'));
        }
        sb.append(String.format("%n== Totals per ground-truth kind (categories are not merged)%n"));
        for (Map<String, Object> s : r.summary()) {
            sb.append(String.format("%-9s %-26s expected %6s predicted %6s correct %6s precision %7s recall %7s f1 %7s%n",
                    s.get("groundTruth"), s.get("category"), ((Integer) s.get("expected")) < 0 ? "n/a" : s.get("expected"), s.get("predicted"), s.get("truePositives"),
                    pct((Double) s.get("precision")), pct((Double) s.get("recall")), pct((Double) s.get("f1"))));
        }
        sb.append(String.format("%nTotal evaluation time: %d ms%n", r.totalMs()));
        return sb.toString();
    }

    private static String table(List<Category> categories) {
        StringBuilder sb = new StringBuilder(String.format("   %-26s %8s %9s %4s %4s %4s %9s %8s %7s %10s%n",
                "category", "expected", "predicted", "TP", "FP", "FN", "precision", "recall", "F1", "unresolved"));
        for (Category c : categories) {
            sb.append(String.format("   %-26s %8s %9d %4d %4d %4d %9s %8s %7s %10d%n", c.name(), c.expected() < 0 ? "n/a" : String.valueOf(c.expected()), c.predicted(),
                    c.truePositives(), c.falsePositives(), c.falseNegatives(), pct(c.precision()), pct(c.recall()),
                    pct(c.f1()), c.unresolved()));
        }
        return sb.toString();
    }

    private static String pct(double v) {
        return Double.isNaN(v) ? "n/a" : String.format(java.util.Locale.ROOT, "%.1f%%", v * 100);
    }

    // ---- files ------------------------------------------------------------------------------------

    private static void copyTree(Path from, Path to) throws IOException {
        try (Stream<Path> walk = Files.walk(from)) {
            for (Path p : walk.toList()) {
                Path target = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(target);
                } else {
                    Files.createDirectories(target.getParent());
                    Files.copy(p, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    private static void clearWorkingTree(Path repo) throws IOException {
        try (Stream<Path> list = Files.list(repo)) {
            for (Path p : list.toList()) {
                if (!p.getFileName().toString().equals(".git")) {
                    deleteTree(p);
                }
            }
        }
    }

    private static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                p.toFile().setWritable(true);
                Files.deleteIfExists(p);
            }
        }
    }

    // ---- command line -------------------------------------------------------------------------------

    public static void main(String[] args) throws IOException {
        Path evaluationDir = Path.of(args.length > 0 && !args[0].startsWith("--") ? args[0] : "evaluation");
        Path reposDir = evaluationDir.resolve("datasets/real");
        Path outDir = evaluationDir.resolve("results");
        Set<String> only = new LinkedHashSet<>();
        boolean solver = true;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--repos" -> reposDir = Path.of(args[++i]);
                case "--out" -> outDir = Path.of(args[++i]);
                case "--only" -> only.addAll(List.of(args[++i].split(",")));
                case "--heuristic" -> solver = false;
                case "--details" -> detailsDir = Path.of(args[++i]);
                default -> {
                }
            }
        }
        Report report = new EvaluationRunner(solver).run(evaluationDir, reposDir, only);
        Files.createDirectories(outDir);
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        String suffix = solver ? "" : "-heuristic";
        Files.writeString(outDir.resolve("results-" + stamp + suffix + ".json"), toJson(report), StandardCharsets.UTF_8);
        Files.writeString(outDir.resolve("latest" + suffix + ".json"), toJson(report), StandardCharsets.UTF_8);
        Files.writeString(outDir.resolve("latest" + suffix + ".csv"), toCsv(report), StandardCharsets.UTF_8);
        System.out.print(toText(report));
        System.out.println("Results written to " + outDir.toAbsolutePath());
    }
}
