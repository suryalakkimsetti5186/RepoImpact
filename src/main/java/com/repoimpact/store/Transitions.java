package com.repoimpact.store;

import com.repoimpact.exec.ExecutionStatus;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * The one place that says which status changes are allowed. Pure data and no I/O, so both the in-memory and the JDBC
 * stores apply the same rules and the rules are tested without a database.
 *
 * <p>Two rules are deliberate:
 * <ul>
 *   <li>A finished run does not change again, except through the existing recovery paths: FAILED and INTERRUPTED
 *       analyses go back to PENDING when they are retried, and a finished execution becomes SUPERSEDED when a newer
 *       execution of the same analysis is created.</li>
 *   <li>An analysis may be completed again (COMPLETED to COMPLETED): a repeated completion replaces the report, as it did
 *       before Phase 7.5. An analysis may also be completed or failed straight from PENDING, as the store always allowed.
 *       A run that is CANCELLED, or that another process already marked INTERRUPTED, cannot be completed late.</li>
 * </ul>
 */
public final class Transitions {

    private static final Map<WorkflowKind, Map<String, Set<String>>> TABLE = new EnumMap<>(WorkflowKind.class);

    static {
        Map<String, Set<String>> analysis = new LinkedHashMap<>();
        analysis.put(RunStatus.PENDING.name(), names(RunStatus.RUNNING, RunStatus.COMPLETED, RunStatus.FAILED, RunStatus.CANCELLED));
        analysis.put(RunStatus.RUNNING.name(), names(RunStatus.COMPLETED, RunStatus.FAILED, RunStatus.INTERRUPTED));
        analysis.put(RunStatus.COMPLETED.name(), names(RunStatus.COMPLETED));
        analysis.put(RunStatus.FAILED.name(), names(RunStatus.PENDING));
        analysis.put(RunStatus.INTERRUPTED.name(), names(RunStatus.PENDING));
        analysis.put(RunStatus.CANCELLED.name(), names());
        TABLE.put(WorkflowKind.ANALYSIS, analysis);

        Map<String, Set<String>> execution = new LinkedHashMap<>();
        execution.put(ExecutionStatus.QUEUED.name(), names(ExecutionStatus.RUNNING, ExecutionStatus.COMPLETED,
                ExecutionStatus.BUILD_FAILED, ExecutionStatus.TIMED_OUT, ExecutionStatus.FAILED, ExecutionStatus.INTERRUPTED,
                ExecutionStatus.NOT_EXECUTED, ExecutionStatus.CANCELLED));
        execution.put(ExecutionStatus.RUNNING.name(), names(ExecutionStatus.COMPLETED, ExecutionStatus.BUILD_FAILED,
                ExecutionStatus.TIMED_OUT, ExecutionStatus.FAILED, ExecutionStatus.INTERRUPTED, ExecutionStatus.NOT_EXECUTED));
        for (ExecutionStatus finished : new ExecutionStatus[]{ExecutionStatus.NOT_EXECUTED, ExecutionStatus.COMPLETED,
                ExecutionStatus.BUILD_FAILED, ExecutionStatus.TIMED_OUT, ExecutionStatus.FAILED, ExecutionStatus.INTERRUPTED,
                ExecutionStatus.CANCELLED}) {
            execution.put(finished.name(), names(ExecutionStatus.SUPERSEDED));
        }
        execution.put(ExecutionStatus.SUPERSEDED.name(), names());
        TABLE.put(WorkflowKind.EXECUTION, execution);
    }

    private Transitions() {
    }

    private static Set<String> names(Enum<?>... values) {
        Set<String> out = new LinkedHashSet<>();
        for (Enum<?> v : values) {
            out.add(v.name());
        }
        return Set.copyOf(out);
    }

    /** True when a run of this kind may move from {@code from} to {@code to}. Unknown statuses are never allowed. */
    public static boolean allowed(WorkflowKind kind, String from, String to) {
        Map<String, Set<String>> rules = TABLE.get(kind);
        if (rules == null || from == null || to == null) {
            return false;
        }
        return rules.getOrDefault(from, Set.of()).contains(to);
    }

    /** @throws IllegalTransitionException when the change is not allowed */
    public static void require(WorkflowKind kind, long runId, String from, String to) {
        if (!allowed(kind, from, to)) {
            throw new IllegalTransitionException(kind, runId, String.valueOf(from), String.valueOf(to));
        }
    }

    /** The statuses a run of this kind can be in before moving to {@code to}. */
    public static Set<String> sources(WorkflowKind kind, String to) {
        Set<String> out = new LinkedHashSet<>();
        Map<String, Set<String>> rules = TABLE.get(kind);
        if (rules != null) {
            rules.forEach((from, targets) -> {
                if (targets.contains(to)) {
                    out.add(from);
                }
            });
        }
        return out;
    }

    /** Every status that has a row in the table of this kind, so a test can check that none was forgotten. */
    public static Set<String> statuses(WorkflowKind kind) {
        Map<String, Set<String>> rules = TABLE.get(kind);
        return rules == null ? Set.of() : Set.copyOf(rules.keySet());
    }

    /** True when no further change is allowed except the recovery moves described above. */
    public static boolean isFinal(WorkflowKind kind, String status) {
        Map<String, Set<String>> rules = TABLE.get(kind);
        if (rules == null || !rules.containsKey(status)) {
            return false;
        }
        Set<String> next = rules.get(status);
        return next.isEmpty() || next.equals(Set.of(ExecutionStatus.SUPERSEDED.name()));
    }
}
