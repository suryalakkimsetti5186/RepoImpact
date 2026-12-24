package com.repoimpact.tia;

public enum SelectionMode {
    /** Recommended tests only (HIGH and MEDIUM). Not a guarantee that nothing else is affected. */
    SELECTIVE,
    /** Recommended tests plus the additional candidates (LOW). */
    CONSERVATIVE
}
