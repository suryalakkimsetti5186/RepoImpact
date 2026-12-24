package com.repoimpact.eval;

/**
 * One true "caller calls callee" relationship according to the Java compiler.
 *
 * @param dispatch false for the method the compiler binds the call to; true for a method that
 *                 overrides it in a subtype of the receiver and could run instead at run time
 */
public record OracleEdge(Site caller, Site callee, boolean dispatch) {
}
