package com.repoimpact.tia;

public enum Recommendation {
    /** HIGH or MEDIUM evidence: run it. */
    SELECTED,
    /** LOW evidence: run it in conservative mode. */
    OPTIONAL,
    /** No relationship between this test and the production code could be established, so nothing can be said. */
    UNMAPPED
}
