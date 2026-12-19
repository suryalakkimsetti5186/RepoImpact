package com.repoimpact.exec;

import java.util.List;

/**
 * What would be run.
 *
 * @param status   READY, or NOT_EXECUTED with a {@code reason}
 * @param arguments arguments for the runner script (Maven options)
 * @param modules  Maven modules that contain the selected tests ("." is the root)
 */
public record ExecutionPlan(ExecutionStatus status, String reason, BuildTool buildTool, List<String> arguments,
                            List<String> modules, List<SelectedTest> tests) {

    public enum BuildTool { MAVEN, GRADLE, UNKNOWN }

    public boolean ready() {
        return status == null;
    }

    static ExecutionPlan notExecuted(String reason, BuildTool tool, List<SelectedTest> tests) {
        return new ExecutionPlan(ExecutionStatus.NOT_EXECUTED, reason, tool, List.of(), List.of(), List.copyOf(tests));
    }

    static ExecutionPlan ready(BuildTool tool, List<String> arguments, List<String> modules, List<SelectedTest> tests) {
        return new ExecutionPlan(null, null, tool, List.copyOf(arguments), List.copyOf(modules), List.copyOf(tests));
    }
}
