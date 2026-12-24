package com.repoimpact.workflow;

import java.util.Locale;

/**
 * The three independent switches of the automatic workflow. Every one defaults to {@code false}.
 *
 * <ul>
 *   <li>{@code autoRunTests}: request execution of the selected tests once analysis and test impact are complete.</li>
 *   <li>{@code autoComment}: schedule pull request comments for finished results (still needs the Phase 7.3 comment
 *       settings, including a token, to be on).</li>
 *   <li>{@code runTestsOnPush}: lets push events take part in automatic execution. It never turns automatic
 *       execution on by itself: with {@code autoRunTests=false} nothing is requested whatever this says.</li>
 * </ul>
 */
public record WorkflowSettings(boolean autoRunTests, boolean autoComment, boolean runTestsOnPush) {

    public static final WorkflowSettings OFF = new WorkflowSettings(false, false, false);

    /**
     * Reads the three raw property values. Blank or missing means false. Anything other than true/false is refused, so
     * a typo in a safety switch stops the start-up instead of silently meaning "off" or "on".
     */
    public static WorkflowSettings parse(String autoRunTests, String autoComment, String runTestsOnPush) {
        return new WorkflowSettings(flag("repoimpact.auto-run-tests", autoRunTests),
                flag("repoimpact.auto-comment", autoComment), flag("repoimpact.run-tests-on-push", runTestsOnPush));
    }

    static boolean flag(String name, String raw) {
        if (raw == null || raw.isBlank()) {
            return false;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException(name + " must be true or false");
        };
    }
}
