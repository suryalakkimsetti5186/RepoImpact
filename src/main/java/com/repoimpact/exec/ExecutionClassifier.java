package com.repoimpact.exec;

import java.util.Locale;

/**
 * Turns the sandbox result and the parsed reports into one run status with a reason. A run is only COMPLETED when tests
 * really ran and produced reports; a successful build with no reports, a missing result or a killed container are never
 * reported as success.
 */
public final class ExecutionClassifier {

    /** @param reason short machine-friendly text, safe to show */
    public record Verdict(ExecutionStatus status, String reason) {
    }

    private ExecutionClassifier() {
    }

    /**
     * @param parsed  parsed result, null when the result could not be read (then {@code parseError} says why)
     * @param selected number of tests that were supposed to run
     */
    public static Verdict classify(SandboxResult sandbox, SurefireReportParser.Parsed parsed, String parseError,
                                   int selected) {
        switch (sandbox.kind()) {
            case START_FAILED:
                return new Verdict(ExecutionStatus.FAILED, "SANDBOX_START_FAILED: " + nullToEmpty(sandbox.error()));
            case TIMED_OUT:
                return new Verdict(ExecutionStatus.TIMED_OUT, "TIMED_OUT: the run was stopped after the time limit");
            case INTERRUPTED:
                return new Verdict(ExecutionStatus.INTERRUPTED, "INTERRUPTED: the run was cancelled");
            default:
                break;
        }
        Integer container = sandbox.exitCode();
        if (container != null && (container == 125 || container == 126 || container == 127)) {
            return new Verdict(ExecutionStatus.FAILED,
                    "SANDBOX_START_FAILED: the container could not be started (docker exit " + container
                            + "); check that the image exists on the executor");
        }
        if (container != null && container == 137) {
            return new Verdict(ExecutionStatus.FAILED,
                    "CONTAINER_KILLED: the container was killed (memory limit exceeded or external stop)");
        }
        if (sandbox.resultTruncated()) {
            return new Verdict(ExecutionStatus.FAILED, "RESULT_TOO_LARGE: the result exceeded the size limit");
        }
        if (parsed == null) {
            if (looksLikeMissingDependencies(sandbox.logTail())) {
                return new Verdict(ExecutionStatus.BUILD_FAILED, missingDependencies());
            }
            return new Verdict(ExecutionStatus.FAILED, "NO_READABLE_RESULT: " + nullToEmpty(parseError));
        }
        Integer maven = parsed.exitCode();
        if (maven != null && maven == 97) {
            return new Verdict(ExecutionStatus.FAILED, "SANDBOX_SETUP_FAILED: the source tree could not be unpacked");
        }
        if (parsed.reportFiles() == 0 && parsed.cases().isEmpty()) {
            if (maven != null && maven != 0) {
                return new Verdict(ExecutionStatus.BUILD_FAILED, looksLikeMissingDependencies(sandbox.logTail())
                        ? missingDependencies() : "BUILD_FAILED: Maven exited with " + maven + " and produced no test reports");
            }
            if (selected > 0) {
                return new Verdict(ExecutionStatus.FAILED,
                        "NO_TESTS_EXECUTED: the build finished but no test reports were produced");
            }
        }
        if (maven == null) {
            return new Verdict(ExecutionStatus.COMPLETED, "COMPLETED: reports were read but no build exit status was reported");
        }
        return new Verdict(ExecutionStatus.COMPLETED, maven == 0 ? "COMPLETED"
                : "COMPLETED: Maven exited with " + maven + " (failing tests or build problems after tests ran)");
    }

    static boolean looksLikeMissingDependencies(String log) {
        String l = nullToEmpty(log).toLowerCase(Locale.ROOT);
        return l.contains("could not resolve dependencies") || l.contains("could not transfer artifact")
                || l.contains("cannot access central") || l.contains("unknown host")
                || l.contains("network is unreachable") || l.contains("plugin resolution")
                || l.contains("the following artifacts could not be resolved")
                || l.contains("was cached in the local repository, resolution will not be reattempted");
    }

    private static String missingDependencies() {
        return "DEPENDENCIES_UNAVAILABLE: a dependency or plugin is not in the offline cache (or the mirror is unreachable);"
                + " warm the cache for this repository";
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
