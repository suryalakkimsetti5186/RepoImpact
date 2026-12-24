package com.repoimpact.tia;

import com.repoimpact.git.ChangeType;
import com.repoimpact.git.ChangedMethod;
import com.repoimpact.graph.DependencyGraph;
import com.repoimpact.impact.ImpactAnalyzer;
import com.repoimpact.impact.ImpactedMethod;
import com.repoimpact.model.CallEdge;
import com.repoimpact.model.MethodNode;
import com.repoimpact.tia.TestMappings.Boundary;
import com.repoimpact.tia.TestMappings.TestMapping;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Modules 3 to 5: from the changed methods to a ranked list of affected tests.
 *
 * <p>Production side: the existing {@link ImpactAnalyzer} walks the production graph backwards from the
 * changed methods, three times (CONFIRMED edges only, then INFERRED too, then all edges), so every
 * production method is reported at the strongest evidence level that reaches it. Test side: each test's
 * boundary methods (from {@link TestMapper}) are looked up in that result. The evidence for a test is
 * the weaker of the two halves: HIGH only when every edge, on both sides, is CONFIRMED.
 *
 * <p>Naming conventions are never treated as proof: a test class named after a class that contains
 * affected methods is only an additional candidate (LOW), and only when no call evidence exists.
 */
public final class TestImpactEngine {

    private static final Pattern TEST_NAME = Pattern.compile("^(.+?)(Tests?|IT|ITCase|TestCase)$|^Test(.+)$");

    private TestImpactEngine() {
    }

    /** A production method reached from a changed method. */
    private record Reach(int rank, int distance, boolean changed, String note, List<String> path) {
    }

    private record Evidence(int rank, ImpactType type, int distance, List<String> path, String reason) {
    }

    /**
     * @param changed          methods changed between base and head
     * @param phase4Impacted   the Phase 4 affected methods; only those reached from a deleted method are used,
     *                         because a deleted method no longer exists in the head graph
     */
    public static TestImpactReport compute(DependencyGraph graph, TestDiscovery.Result discovery, TestMappings mappings,
                                           Collection<ChangedMethod> changed, Collection<ImpactedMethod> phase4Impacted) {
        Set<String> testFiles = discovery.testFiles();
        Set<String> deleted = new HashSet<>();
        Set<String> seedIds = new LinkedHashSet<>();
        Set<String> modified = new HashSet<>();
        for (ChangedMethod c : changed) {
            if (c.type() == ChangeType.DELETED) {
                deleted.add(c.methodId());
            } else if (graph.contains(c.methodId())) {
                seedIds.add(c.methodId());
                modified.add(c.methodId());
            }
        }
        // Callers of deleted methods exist only in the old code; Phase 4 found them. They start the search too,
        // with the confidence Phase 4 gave them.
        Map<String, Integer> floor = new HashMap<>();
        for (ImpactedMethod m : phase4Impacted) {
            if (!m.path().isEmpty() && deleted.contains(m.path().get(0)) && graph.contains(m.methodId())) {
                seedIds.add(m.methodId());
                floor.merge(m.methodId(), m.confidence().ordinal(), Math::min);
            }
        }

        Set<String> prodSeeds = new LinkedHashSet<>();
        Set<String> testSeeds = new LinkedHashSet<>();
        for (String id : seedIds) {
            (isTest(graph, testFiles, id) ? testSeeds : prodSeeds).add(id);
        }

        Map<String, Reach> reach = reverseReach(graph, testFiles, prodSeeds, floor, modified);

        List<DiscoveredTest> tests = discovery.tests();
        List<TestImpact> impacts = new ArrayList<>();
        int disabled = 0;
        int executable = 0;
        Map<String, Set<String>> affectedClassMethods = affectedByClass(graph, reach);
        Map<String, List<String>> productionClassesByOutermost = productionClasses(graph, testFiles);

        for (DiscoveredTest test : tests) {
            if (test.disabled()) {
                disabled++;
                continue;
            }
            executable++;
            TestMapping mapping = mappings.byTestId().get(test.testId());
            Evidence best = bestEvidence(graph, mapping, reach, testSeeds, test);
            if (best == null) {
                best = namingEvidence(graph, discovery, test, affectedClassMethods, productionClassesByOutermost);
            }
            if (best != null) {
                impacts.add(toImpact(test, best));
            } else if (mapping == null || mapping.boundaries().isEmpty()) {
                impacts.add(new TestImpact(test.testId(), ImpactType.CANDIDATE, TestConfidence.LOW,
                        "No call from this test into the production code could be established, so its relationship"
                                + " to this change is unknown", Recommendation.UNMAPPED, 0, List.of(test.nodeId())));
            }
        }
        impacts.sort(Comparator.comparing((TestImpact i) -> i.recommendation().ordinal())
                .thenComparing(i -> i.confidence().ordinal())
                .thenComparing(i -> i.impactType().ordinal())
                .thenComparingInt(TestImpact::distance)
                .thenComparing(TestImpact::testId));

        TestImpactSummary summary = summarize(impacts, executable, disabled, changed.size(),
                (int) reach.values().stream().filter(r -> !r.changed()).count());
        return new TestImpactReport(tests, mappings.dependencies(), impacts, summary, discovery.warnings());
    }

    // ---------------------------------------------------------------- production side

    private static Map<String, Reach> reverseReach(DependencyGraph graph, Set<String> testFiles, Set<String> seeds,
                                                   Map<String, Integer> floor, Set<String> modified) {
        List<MethodNode> prodNodes = graph.nodes().stream().filter(n -> !testFiles.contains(n.file())).toList();
        Set<String> prodIds = new HashSet<>();
        prodNodes.forEach(n -> prodIds.add(n.id()));
        List<CallEdge> prodEdges = graph.edges().stream()
                .filter(e -> prodIds.contains(e.callerId()) && prodIds.contains(e.calleeId())).toList();

        Map<String, Reach> reach = new LinkedHashMap<>();
        for (int rank = 0; rank <= 2; rank++) {
            final int level = rank;
            List<CallEdge> usable = prodEdges.stream().filter(e -> e.confidence().ordinal() <= level).toList();
            DependencyGraph levelGraph = DependencyGraph.of(prodNodes, usable);
            List<String> start = seeds.stream().filter(s -> floor.getOrDefault(s, 0) <= level).toList();
            for (String s : start) {
                reach.putIfAbsent(s, new Reach(Math.max(rank, floor.getOrDefault(s, 0)), 0, true,
                        modified.contains(s) ? "was changed" : "calls a deleted method", List.of(s)));
            }
            for (ImpactedMethod m : new ImpactAnalyzer().analyze(levelGraph, start, ImpactAnalyzer.Traversal.BFS).impacted()) {
                reach.putIfAbsent(m.methodId(), new Reach(rank, m.distance(), false, "", m.path()));
            }
        }
        return reach;
    }

    private static boolean isTest(DependencyGraph graph, Set<String> testFiles, String id) {
        return graph.node(id).map(MethodNode::file).filter(testFiles::contains).isPresent();
    }

    // ---------------------------------------------------------------- one test

    private static Evidence bestEvidence(DependencyGraph graph, TestMapping mapping, Map<String, Reach> reach,
                                         Set<String> testSeeds, DiscoveredTest test) {
        if (mapping == null) {
            return null;
        }
        List<Evidence> all = new ArrayList<>();
        for (Map.Entry<String, Integer> e : mapping.testSideRank().entrySet()) {
            if (testSeeds.contains(e.getKey())) {
                List<String> path = mapping.testSidePath().get(e.getKey());
                String reason = e.getKey().equals(test.nodeId())
                        ? "The test method itself was added or modified"
                        : "Calls " + e.getKey() + ", test code that was changed" + describeRank(e.getValue());
                all.add(new Evidence(e.getValue(), ImpactType.DIRECT, path.size() - 1, path, reason));
            }
        }
        for (Boundary b : mapping.boundaries()) {
            Reach r = reach.get(b.productionId());
            if (r == null) {
                continue;
            }
            int rank = Math.max(b.rank(), r.rank());
            List<String> full = new ArrayList<>(b.fullPath());
            List<String> down = new ArrayList<>(r.path());
            java.util.Collections.reverse(down);
            full.addAll(down.subList(1, down.size()));
            int distance = b.path().size() + r.distance();
            // DIRECT as in Phase 2: the first production method the test touches is a changed method or calls one itself.
            ImpactType type = r.distance() <= 1 ? ImpactType.DIRECT : ImpactType.INDIRECT;
            all.add(new Evidence(rank, type, distance, full, reasonFor(b, r, rank, graph)));
        }
        return all.stream().min(Comparator.comparingInt(Evidence::rank)
                .thenComparing(Evidence::type)
                .thenComparingInt(Evidence::distance)
                .thenComparing(ev -> String.join(">", ev.path()))).orElse(null);
    }

    private static String reasonFor(Boundary b, Reach r, int rank, DependencyGraph graph) {
        String changedId = r.path().get(0);
        String how = switch (b.strategy()) {
            case DIRECT_CALL -> "Calls " + b.productionId() + " directly";
            case HELPER_CALL -> "Calls " + b.productionId() + " through test helper " + b.path().get(b.path().size() - 1);
            case LIFECYCLE -> "Runs " + b.productionId() + " from setup code " + b.path().get(0);
            case REFLECTION -> "Looks up " + b.productionId() + " by name through reflection";
        };
        String target = r.changed()
                ? ", which " + r.note()
                : ", which reaches the changed " + changedId + " through " + r.distance() + " production call(s)";
        return how + target + describeRank(rank);
    }

    private static String describeRank(int rank) {
        return switch (rank) {
            case 0 -> " (every call on the path is CONFIRMED)";
            case 1 -> " (the path includes INFERRED calls, e.g. overriding methods)";
            default -> " (the path includes UNKNOWN or reflective links, so it is not a verified path)";
        };
    }

    private static TestImpact toImpact(DiscoveredTest test, Evidence e) {
        TestConfidence conf = TestConfidence.fromRank(e.rank());
        if (conf == TestConfidence.LOW) {
            return new TestImpact(test.testId(), ImpactType.CANDIDATE, conf, e.reason(), Recommendation.OPTIONAL,
                    e.distance(), e.path());
        }
        return new TestImpact(test.testId(), e.type(), conf, e.reason(), Recommendation.SELECTED, e.distance(), e.path());
    }

    // ---------------------------------------------------------------- naming (never proof)

    private static Map<String, Set<String>> affectedByClass(DependencyGraph graph, Map<String, Reach> reach) {
        Map<String, Set<String>> out = new HashMap<>();
        for (String id : reach.keySet()) {
            graph.node(id).ifPresent(n -> out.computeIfAbsent(n.className(), k -> new TreeSet<>()).add(n.name()));
        }
        return out;
    }

    private static Map<String, List<String>> productionClasses(DependencyGraph graph, Set<String> testFiles) {
        Map<String, Set<String>> byName = new HashMap<>();
        for (MethodNode n : graph.nodes()) {
            if (testFiles.contains(n.file())) {
                continue;
            }
            String outermost = outermost(n.simpleClassName());
            byName.computeIfAbsent(outermost, k -> new TreeSet<>()).add(topLevelQualified(n));
        }
        Map<String, List<String>> out = new HashMap<>();
        byName.forEach((k, v) -> out.put(k, new ArrayList<>(v)));
        return out;
    }

    private static String outermost(String simpleClassName) {
        int dot = simpleClassName.indexOf('.');
        return dot < 0 ? simpleClassName : simpleClassName.substring(0, dot);
    }

    /** Qualified name of the top-level class that contains the node's class. */
    private static String topLevelQualified(MethodNode n) {
        String simple = n.simpleClassName();
        String pkg = n.className().substring(0, n.className().length() - simple.length());
        return pkg + outermost(simple);
    }

    private static Evidence namingEvidence(DependencyGraph graph, TestDiscovery.Result d, DiscoveredTest test,
                                           Map<String, Set<String>> affected, Map<String, List<String>> productionByName) {
        String testClass = test.className();
        String simple = testClass.substring(test.packageName().isEmpty() ? 0 : test.packageName().length() + 1);
        Matcher m = TEST_NAME.matcher(outermost(simple));
        if (!m.matches()) {
            return null;
        }
        String base = m.group(1) != null ? m.group(1) : m.group(3);
        List<String> candidates = productionByName.getOrDefault(base, List.of());
        if (candidates.isEmpty()) {
            return null;
        }
        String chosen = null;
        for (String c : candidates) {
            String pkg = c.contains(".") ? c.substring(0, c.lastIndexOf('.')) : "";
            if (pkg.equals(test.packageName())) {
                chosen = c;
            }
        }
        if (chosen == null && candidates.size() == 1) {
            chosen = candidates.get(0);
        }
        if (chosen == null) {
            return null;
        }
        List<String> methods = new ArrayList<>();
        for (Map.Entry<String, Set<String>> e : affected.entrySet()) {
            if (e.getKey().equals(chosen) || e.getKey().startsWith(chosen + ".") || e.getKey().startsWith(chosen + "$")) {
                for (String name : e.getValue()) {
                    methods.add(e.getKey() + "#" + name);
                }
            }
        }
        if (methods.isEmpty()) {
            return null;
        }
        String shown = String.join(", ", methods.subList(0, Math.min(3, methods.size())));
        return new Evidence(2, ImpactType.CANDIDATE, 0, List.of(test.nodeId()),
                "Naming convention only: " + simple + " is named after " + chosen + ", which has affected methods ("
                        + shown + (methods.size() > 3 ? ", ..." : "") + "), but no call path from this test was found."
                        + " A matching name is not evidence that the test covers them");
    }

    // ---------------------------------------------------------------- summary

    private static TestImpactSummary summarize(List<TestImpact> impacts, int executable, int disabled, int changed, int affectedProduction) {
        int selected = 0;
        int optional = 0;
        int unmapped = 0;
        Map<String, Integer> byConfidence = new LinkedHashMap<>();
        Map<String, Integer> byType = new LinkedHashMap<>();
        for (TestConfidence c : TestConfidence.values()) {
            byConfidence.put(c.name(), 0);
        }
        for (ImpactType t : ImpactType.values()) {
            byType.put(t.name(), 0);
        }
        for (TestImpact i : impacts) {
            switch (i.recommendation()) {
                case SELECTED -> selected++;
                case OPTIONAL -> optional++;
                case UNMAPPED -> unmapped++;
            }
            if (i.recommendation() != Recommendation.UNMAPPED) {
                byConfidence.merge(i.confidence().name(), 1, Integer::sum);
                byType.merge(i.impactType().name(), 1, Integer::sum);
            }
        }
        int notAffected = executable - selected - optional - unmapped;
        double reductionSelective = executable == 0 ? 0 : 1.0 - (double) selected / executable;
        double reductionConservative = executable == 0 ? 0 : 1.0 - (double) (selected + optional) / executable;
        return new TestImpactSummary(executable, disabled, changed, affectedProduction, selected, optional, unmapped,
                notAffected, byConfidence, byType, reductionSelective, reductionConservative, 0);
    }
}
