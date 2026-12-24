package com.repoimpact.graph;

import com.repoimpact.model.CallEdge;
import com.repoimpact.model.Confidence;
import com.repoimpact.model.MethodNode;

import java.util.List;

/**
 * How the dependency graph changed from a base commit to a head commit.
 *
 * <p>Nodes are matched by method id and edges by (caller id, callee id). An edge whose confidence
 * changed is neither added nor removed; it is reported in {@link #confidenceChanges()}.
 *
 * @param addedNodes        methods only in the head graph (head versions)
 * @param removedNodes      methods only in the base graph (base versions)
 * @param retainedNodes     methods in both graphs (head versions)
 * @param addedEdges        dependencies only in the head graph
 * @param removedEdges      dependencies only in the base graph
 * @param retainedEdges     dependencies in both graphs (head versions)
 * @param confidenceChanges retained dependencies whose confidence differs
 * @param changedDependencies per retained method whose set of callees changed, what was added and removed
 */
public record GraphComparisonResult(
        List<MethodNode> addedNodes,
        List<MethodNode> removedNodes,
        List<MethodNode> retainedNodes,
        List<CallEdge> addedEdges,
        List<CallEdge> removedEdges,
        List<CallEdge> retainedEdges,
        List<ConfidenceChange> confidenceChanges,
        List<DependencyChange> changedDependencies) {

    /** A dependency that exists in both graphs but is trusted differently. */
    public record ConfidenceChange(String callerId, String calleeId, Confidence before, Confidence after) {

        /** True when the head graph trusts the dependency less than the base graph did. */
        public boolean weakened() {
            return after.ordinal() > before.ordinal();
        }
    }

    /** What happened to the outgoing dependencies of one method that exists in both graphs. */
    public record DependencyChange(String methodId, List<String> addedCallees, List<String> removedCallees) {
    }

    public boolean isUnchanged() {
        return addedNodes.isEmpty() && removedNodes.isEmpty() && addedEdges.isEmpty()
                && removedEdges.isEmpty() && confidenceChanges.isEmpty();
    }
}
