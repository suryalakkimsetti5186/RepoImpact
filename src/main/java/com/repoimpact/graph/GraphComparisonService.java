package com.repoimpact.graph;

import com.repoimpact.analysis.AnalysisResult;
import com.repoimpact.graph.GraphComparisonResult.ConfidenceChange;
import com.repoimpact.graph.GraphComparisonResult.DependencyChange;
import com.repoimpact.model.CallEdge;
import com.repoimpact.model.MethodNode;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Compares the dependency graph of a base commit with the graph of a head commit.
 *
 * <p>Each graph is built from its own commit, so a dependency that existed only in the base (for
 * example a call that was removed) is visible here even though the head code no longer contains it.
 * The graphs are only read; the comparison never changes them.
 */
public class GraphComparisonService {

    /** Compares two analysis results; either may be empty (no files, or a file tree that did not exist). */
    public GraphComparisonResult compare(AnalysisResult base, AnalysisResult head) {
        return compare(DependencyGraph.from(base), DependencyGraph.from(head));
    }

    public GraphComparisonResult compare(DependencyGraph base, DependencyGraph head) {
        DependencyGraph baseGraph = base == null ? DependencyGraph.empty() : base;
        DependencyGraph headGraph = head == null ? DependencyGraph.empty() : head;

        Map<String, MethodNode> baseNodes = nodesById(baseGraph);
        Map<String, MethodNode> headNodes = nodesById(headGraph);
        List<MethodNode> added = new ArrayList<>();
        List<MethodNode> removed = new ArrayList<>();
        List<MethodNode> retained = new ArrayList<>();
        headNodes.forEach((id, n) -> (baseNodes.containsKey(id) ? retained : added).add(n));
        baseNodes.forEach((id, n) -> {
            if (!headNodes.containsKey(id)) {
                removed.add(n);
            }
        });

        Map<String, CallEdge> baseEdges = edgesByKey(baseGraph);
        Map<String, CallEdge> headEdges = edgesByKey(headGraph);
        List<CallEdge> addedEdges = new ArrayList<>();
        List<CallEdge> removedEdges = new ArrayList<>();
        List<CallEdge> retainedEdges = new ArrayList<>();
        List<ConfidenceChange> confidenceChanges = new ArrayList<>();
        headEdges.forEach((key, e) -> {
            CallEdge before = baseEdges.get(key);
            if (before == null) {
                addedEdges.add(e);
            } else {
                retainedEdges.add(e);
                if (before.confidence() != e.confidence()) {
                    confidenceChanges.add(new ConfidenceChange(e.callerId(), e.calleeId(), before.confidence(), e.confidence()));
                }
            }
        });
        baseEdges.forEach((key, e) -> {
            if (!headEdges.containsKey(key)) {
                removedEdges.add(e);
            }
        });

        Comparator<MethodNode> byId = Comparator.comparing(MethodNode::id);
        Comparator<CallEdge> byEdge = Comparator.comparing(CallEdge::callerId).thenComparing(CallEdge::calleeId);
        added.sort(byId);
        removed.sort(byId);
        retained.sort(byId);
        addedEdges.sort(byEdge);
        removedEdges.sort(byEdge);
        retainedEdges.sort(byEdge);
        confidenceChanges.sort(Comparator.comparing(ConfidenceChange::callerId).thenComparing(ConfidenceChange::calleeId));

        return new GraphComparisonResult(
                List.copyOf(added), List.copyOf(removed), List.copyOf(retained),
                List.copyOf(addedEdges), List.copyOf(removedEdges), List.copyOf(retainedEdges),
                List.copyOf(confidenceChanges),
                changedDependencies(baseNodes.keySet(), headNodes.keySet(), addedEdges, removedEdges));
    }

    /** For methods present in both graphs: which callees they gained and lost. */
    private static List<DependencyChange> changedDependencies(java.util.Set<String> baseIds, java.util.Set<String> headIds,
                                                              List<CallEdge> addedEdges, List<CallEdge> removedEdges) {
        Map<String, TreeSet<String>> gained = new LinkedHashMap<>();
        Map<String, TreeSet<String>> lost = new LinkedHashMap<>();
        for (CallEdge e : addedEdges) {
            if (baseIds.contains(e.callerId())) {
                gained.computeIfAbsent(e.callerId(), k -> new TreeSet<>()).add(e.calleeId());
            }
        }
        for (CallEdge e : removedEdges) {
            if (headIds.contains(e.callerId())) {
                lost.computeIfAbsent(e.callerId(), k -> new TreeSet<>()).add(e.calleeId());
            }
        }
        TreeSet<String> callers = new TreeSet<>(gained.keySet());
        callers.addAll(lost.keySet());
        List<DependencyChange> out = new ArrayList<>();
        for (String caller : callers) {
            out.add(new DependencyChange(caller,
                    List.copyOf(gained.getOrDefault(caller, new TreeSet<>())),
                    List.copyOf(lost.getOrDefault(caller, new TreeSet<>()))));
        }
        return List.copyOf(out);
    }

    private static Map<String, MethodNode> nodesById(DependencyGraph g) {
        Map<String, MethodNode> out = new LinkedHashMap<>();
        for (MethodNode n : g.nodes()) {
            out.putIfAbsent(normalize(n.id()), n);
        }
        return out;
    }

    private static Map<String, CallEdge> edgesByKey(DependencyGraph g) {
        Map<String, CallEdge> out = new LinkedHashMap<>();
        for (CallEdge e : g.edges()) {
            out.putIfAbsent(normalize(e.callerId()) + "->" + normalize(e.calleeId()), e);
        }
        return out;
    }

    /** Ids come from the same scheme in both commits; stray whitespace is the only thing to normalise. */
    private static String normalize(String id) {
        return id.replaceAll("\\s+", "");
    }
}
