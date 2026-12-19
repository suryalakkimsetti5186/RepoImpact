package com.repoimpact.impact;

import com.repoimpact.graph.DependencyGraph;
import com.repoimpact.impact.ImpactedMethod.Relationship;
import com.repoimpact.model.CallEdge;
import com.repoimpact.model.Confidence;
import com.repoimpact.model.MethodNode;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Phase 2: finds the methods that may be affected when some methods change, by walking
 * call edges backwards from the changed methods.
 *
 * <p>BFS reaches every method by its shortest chain, so {@code distance} and {@code path} are the
 * shortest. DFS finds the same set of methods but may report a longer chain. Both mark a method as
 * DIRECT only if it calls a changed method itself. Cycles are handled by a visited set.
 */
public class ImpactAnalyzer {

    public enum Traversal { BFS, DFS }

    private record State(List<String> path, Confidence confidence) {
    }

    public ImpactResult analyze(DependencyGraph graph, Collection<String> changedIds, Traversal traversal) {
        Set<String> changed = new LinkedHashSet<>();
        List<String> notFound = new ArrayList<>();
        for (String id : changedIds) {
            if (graph.contains(id)) {
                changed.add(id);
            } else {
                notFound.add(id);
            }
        }

        Map<String, State> reached = new LinkedHashMap<>();
        Set<String> visited = new HashSet<>(changed);
        Deque<String> frontier = new ArrayDeque<>();
        Map<String, State> states = new LinkedHashMap<>();
        for (String id : changed) {
            states.put(id, new State(List.of(id), Confidence.CONFIRMED));
            frontier.add(id);
        }

        while (!frontier.isEmpty()) {
            // BFS takes from the front of the queue, DFS from the top of the stack.
            String current = traversal == Traversal.BFS ? frontier.pollFirst() : frontier.pollLast();
            State from = states.get(current);
            for (CallEdge edge : graph.incoming(current)) {
                String caller = edge.callerId();
                if (visited.add(caller)) {
                    List<String> path = new ArrayList<>(from.path());
                    path.add(caller);
                    State s = new State(path, weakest(from.confidence(), edge.confidence()));
                    states.put(caller, s);
                    reached.put(caller, s);
                    frontier.add(caller);
                }
            }
        }

        List<ImpactedMethod> impacted = new ArrayList<>();
        for (Map.Entry<String, State> e : reached.entrySet()) {
            String id = e.getKey();
            MethodNode node = graph.node(id).orElseThrow();
            boolean direct = graph.outgoing(id).stream().anyMatch(o -> changed.contains(o.calleeId()));
            impacted.add(new ImpactedMethod(
                    id,
                    node.className(),
                    node.file(),
                    direct ? Relationship.DIRECT : Relationship.INDIRECT,
                    e.getValue().path().size() - 1,
                    e.getValue().confidence(),
                    e.getValue().path()));
        }
        impacted.sort(Comparator.comparingInt(ImpactedMethod::distance).thenComparing(ImpactedMethod::methodId));
        return new ImpactResult(new ArrayList<>(changed), notFound, impacted);
    }

    private static Confidence weakest(Confidence a, Confidence b) {
        return a.ordinal() >= b.ordinal() ? a : b;
    }
}
