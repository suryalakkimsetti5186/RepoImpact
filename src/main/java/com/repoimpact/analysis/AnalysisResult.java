package com.repoimpact.analysis;

import com.repoimpact.model.CallEdge;
import com.repoimpact.model.Confidence;
import com.repoimpact.model.MethodNode;

import java.util.List;

/** Everything the analyzer learned about one repository. */
public record AnalysisResult(
        int filesParsed,
        List<String> classNames,
        List<MethodNode> methods,
        List<CallEdge> edges,
        List<String> warnings,
        Stats stats) {

    /**
     * How call sites were handled.
     *
     * @param solverResolved resolved to an exact declaration in the repository by JavaSymbolSolver
     * @param external       resolved to a JDK or library method, so not a dependency inside the repository
     * @param untracked      resolved to source that is not tracked (anonymous class, skipped duplicate)
     * @param solverFailed   JavaSymbolSolver could not resolve; the heuristic fallback was used
     */
    public record Stats(int solverResolved, int external, int untracked, int solverFailed) {
    }

    public boolean hasEdge(String callerId, String calleeId, Confidence confidence) {
        return edges.stream().anyMatch(e -> e.callerId().equals(callerId)
                && e.calleeId().equals(calleeId) && e.confidence() == confidence);
    }

    public List<CallEdge> edgesFrom(String callerId) {
        return edges.stream().filter(e -> e.callerId().equals(callerId)).toList();
    }
}
