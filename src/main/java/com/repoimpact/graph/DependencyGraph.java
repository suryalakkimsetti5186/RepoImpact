package com.repoimpact.graph;

import com.repoimpact.analysis.AnalysisResult;
import com.repoimpact.model.CallEdge;
import com.repoimpact.model.MethodNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Directed call graph. An edge {@code A -> B} means "A calls B".
 *
 * <p>Impact analysis walks the edges backwards (from a changed method to the
 * methods that call it), so incoming edges are indexed for fast lookup.
 */
public final class DependencyGraph {

    private final Map<String, MethodNode> nodes = new LinkedHashMap<>();
    private final Map<String, List<CallEdge>> incoming = new HashMap<>();
    private final Map<String, List<CallEdge>> outgoing = new HashMap<>();
    private int edgeCount;

    private DependencyGraph() {
    }

    public static DependencyGraph from(AnalysisResult result) {
        return of(result.methods(), result.edges());
    }

    public static DependencyGraph of(List<MethodNode> methods, List<CallEdge> edges) {
        DependencyGraph g = new DependencyGraph();
        for (MethodNode m : methods) {
            g.nodes.put(m.id(), m);
        }
        for (CallEdge e : edges) {
            if (g.nodes.containsKey(e.callerId()) && g.nodes.containsKey(e.calleeId())) {
                g.incoming.computeIfAbsent(e.calleeId(), k -> new ArrayList<>()).add(e);
                g.outgoing.computeIfAbsent(e.callerId(), k -> new ArrayList<>()).add(e);
                g.edgeCount++;
            }
        }
        return g;
    }

    /** A graph with no methods and no edges (an empty repository, or a file tree before the first commit). */
    public static DependencyGraph empty() {
        return of(List.of(), List.of());
    }

    /** Every method, in the order they were added. The list is a copy. */
    public List<MethodNode> nodes() {
        return List.copyOf(nodes.values());
    }

    /** Every edge whose two ends are nodes of this graph. The list is a copy. */
    public List<CallEdge> edges() {
        List<CallEdge> all = new ArrayList<>(edgeCount);
        for (MethodNode n : nodes.values()) {
            all.addAll(outgoing.getOrDefault(n.id(), List.of()));
        }
        return List.copyOf(all);
    }

    public Optional<MethodNode> node(String id) {
        return Optional.ofNullable(nodes.get(id));
    }

    public boolean contains(String id) {
        return nodes.containsKey(id);
    }

    /** Edges where some method calls {@code calleeId}. */
    public List<CallEdge> incoming(String calleeId) {
        return incoming.getOrDefault(calleeId, List.of());
    }

    /** Edges where {@code callerId} calls some method. */
    public List<CallEdge> outgoing(String callerId) {
        return outgoing.getOrDefault(callerId, List.of());
    }

    public int nodeCount() {
        return nodes.size();
    }

    public int edgeCount() {
        return edgeCount;
    }
}
