package com.repoimpact.eval;

import com.repoimpact.analysis.AnalysisResult;
import com.repoimpact.model.CallEdge;
import com.repoimpact.model.Confidence;
import com.repoimpact.model.EdgeKind;
import com.repoimpact.model.MethodNode;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Measures how accurate the analyzer's call links are, using the compiler's answer as truth.
 *
 * <p>Three comparisons, because the confidence levels make different promises:
 * <ul>
 *   <li><b>CONFIRMED</b> promises the exact method the compiler binds the call to.</li>
 *   <li><b>CONFIRMED + INFERRED</b> promises the real target, or a method that could run in its
 *       place through overriding, so it is compared with every possible run-time target.</li>
 *   <li><b>All links</b> adds UNKNOWN guesses.</li>
 * </ul>
 */
public final class AccuracyEvaluator {

    public static final String CONFIRMED_ROW = "CONFIRMED vs exact call targets";
    public static final String LIKELY_ROW = "CONFIRMED+INFERRED vs possible targets";
    public static final String ALL_ROW = "All links (with UNKNOWN) vs possible targets";

    private AccuracyEvaluator() {
    }

    /**
     * The compiler's answer in the analyzer's terms.
     *
     * @param exact     "caller -> callee" for the method each call binds to
     * @param possible  {@code exact} plus overriding methods that could run instead
     * @param untracked links skipped because an end is not a tracked method
     */
    public record Truth(Set<String> exact, Set<String> possible, int untracked) {
    }

    public static Truth truth(AnalysisResult analysis, JavacOracle.Result oracle) {
        Map<String, String> idBySite = new HashMap<>();
        for (MethodNode m : analysis.methods()) {
            idBySite.put(new Site(m.file(), m.startLine()).key(), m.id());
        }

        Set<String> exact = new LinkedHashSet<>();
        Set<String> possible = new LinkedHashSet<>();
        int untracked = 0;
        for (OracleEdge e : oracle.edges()) {
            String caller = idBySite.get(e.caller().key());
            String callee = idBySite.get(e.callee().key());
            if (caller == null || callee == null) {
                untracked++;
                continue;
            }
            String link = caller + " -> " + callee;
            possible.add(link);
            if (!e.dispatch()) {
                exact.add(link);
            }
        }
        return new Truth(exact, possible, untracked);
    }

    public static AccuracyReport evaluate(AnalysisResult analysis, JavacOracle.Result oracle) {
        Truth truth = truth(analysis, oracle);
        Set<String> exact = truth.exact();
        Set<String> possible = truth.possible();
        int untracked = truth.untracked();

        List<CallEdge> calls = analysis.edges().stream().filter(e -> e.kind() == EdgeKind.CALL).toList();
        Set<String> confirmed = links(calls, Confidence.CONFIRMED);
        Set<String> likely = links(calls, Confidence.CONFIRMED, Confidence.INFERRED);
        Set<String> all = links(calls, Confidence.values());

        List<Metrics> rows = List.of(
                metrics(CONFIRMED_ROW, confirmed, exact),
                metrics(LIKELY_ROW, likely, possible),
                metrics(ALL_ROW, all, possible));

        Set<String> missing = new TreeSet<>(possible);
        missing.removeAll(likely);
        Set<String> extra = new TreeSet<>(likely);
        extra.removeAll(possible);
        return new AccuracyReport(rows, missing, extra, untracked, oracle.compilerErrors());
    }

    private static Set<String> links(List<CallEdge> edges, Confidence... levels) {
        Set<Confidence> wanted = Set.of(levels);
        Set<String> out = new LinkedHashSet<>();
        for (CallEdge e : edges) {
            if (wanted.contains(e.confidence())) {
                out.add(e.callerId() + " -> " + e.calleeId());
            }
        }
        return out;
    }

    private static Metrics metrics(String name, Set<String> predicted, Set<String> expected) {
        Set<String> hit = new LinkedHashSet<>(predicted);
        hit.retainAll(expected);
        return new Metrics(name, hit.size(), predicted.size(), expected.size());
    }
}
