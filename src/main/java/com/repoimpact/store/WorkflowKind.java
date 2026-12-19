package com.repoimpact.store;

/** The three kinds of run that have a lifecycle of their own. The kind also names the stage of the pipeline. */
public enum WorkflowKind {
    /** The impact analysis of one delivery ({@code analysis_run}). */
    ANALYSIS,
    /** The test impact analysis that follows it ({@code test_impact_run}). */
    TEST_IMPACT,
    /** A test execution ({@code test_execution_run}). */
    EXECUTION
}
