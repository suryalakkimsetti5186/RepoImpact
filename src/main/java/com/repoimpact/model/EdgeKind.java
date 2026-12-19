package com.repoimpact.model;

/** Why an edge exists. Evaluation against the compiler only covers {@link #CALL} edges. */
public enum EdgeKind {
    /** The caller contains a call, method reference or object creation that targets the callee. */
    CALL,
    /** The language runs the callee implicitly: a constructor runs initializers, a static method triggers static initializers. */
    INITIALIZATION,
    /** The caller creates an anonymous class object whose method is the callee. */
    CREATION
}
