package com.repoimpact.tia;

public enum ImpactType {
    /**
     * The test itself (or its helper or setup code) was changed, or the first production method it calls is a
     * changed method or calls one directly (Phase 2's DIRECT relationship).
     */
    DIRECT,
    /** The test reaches a changed method only through two or more production calls. */
    INDIRECT,
    /** Weak evidence only; see the confidence and the reason. */
    CANDIDATE
}
