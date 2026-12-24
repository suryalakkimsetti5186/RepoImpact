package com.repoimpact.git;

/** What happened to a method between two commits. */
public enum MethodChangeType {
    /** In the new commit only. */
    ADDED,
    /** In the old commit only, and no reliable rename was found. */
    DELETED,
    /** Same method (same class and name), different code or signature. */
    MODIFIED,
    /** Same code under a different name or in a different class, found with enough confidence. */
    RENAMED,
    /** Same method, same code (comments and formatting do not count). */
    UNCHANGED
}
