package com.repoimpact.exec;

/**
 * What to do with pull requests that come from another repository. The only policy is {@code DENY}: their code is
 * analysed and reported but never executed. Other values are refused at start-up instead of being silently ignored, so
 * nobody believes fork execution is on when it is not.
 */
public final class ExecutionForkPolicy {

    public static final String DENY = "DENY";

    private ExecutionForkPolicy() {
    }

    /** @throws IllegalStateException for anything but DENY (case and surrounding spaces ignored) */
    public static String validate(String configured) {
        String value = configured == null ? "" : configured.trim();
        if (!value.equalsIgnoreCase(DENY)) {
            throw new IllegalStateException("repoimpact.execution.fork-pull-requests must be DENY: executing code from "
                    + "forks is not supported");
        }
        return DENY;
    }
}
