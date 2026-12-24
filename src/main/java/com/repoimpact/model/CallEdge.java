package com.repoimpact.model;

/**
 * A "caller calls callee" relationship between two methods.
 * The impact engine walks these edges in reverse.
 *
 * @param kind why the edge exists; it is not part of the edge's identity in graph comparisons
 */
public record CallEdge(String callerId, String calleeId, Confidence confidence, EdgeKind kind) {

    public CallEdge(String callerId, String calleeId, Confidence confidence) {
        this(callerId, calleeId, confidence, EdgeKind.CALL);
    }
}
