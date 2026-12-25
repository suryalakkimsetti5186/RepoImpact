package com.repoimpact.config;

import java.util.function.Function;

/**
 * The configuration the start-up checks look at. Plain values, so the checks run without Spring. {@link #from} reads them
 * from the same property keys the application itself uses ({@code application.properties}).
 */
public record StartupSettings(
        String dbUrl, String dbUser, String dbPassword, int dbWaitSeconds,
        String webhookSecret, String githubToken, String commentToken, String allowedRepositories, String githubApiBaseUrl,
        boolean checkGithub, boolean commentsEnabled, boolean autoComment, boolean autoRunTests, boolean runTestsOnPush,
        boolean executionEnabled, String workspace,
        String adminUsername, String adminPasswordHash, String userUsername, String userPasswordHash, String userRepositories) {

    public static final int DEFAULT_DB_WAIT_SECONDS = 30;

    public StartupSettings {
        dbUrl = blankToEmpty(dbUrl);
        dbUser = blankToEmpty(dbUser);
        dbPassword = dbPassword == null ? "" : dbPassword;
        webhookSecret = webhookSecret == null ? "" : webhookSecret;
        githubToken = blankToEmpty(githubToken);
        commentToken = blankToEmpty(commentToken);
        allowedRepositories = blankToEmpty(allowedRepositories);
        githubApiBaseUrl = blankToEmpty(githubApiBaseUrl).isEmpty() ? "https://api.github.com" : githubApiBaseUrl.trim();
        workspace = blankToEmpty(workspace);
        adminUsername = blankToEmpty(adminUsername);
        adminPasswordHash = blankToEmpty(adminPasswordHash);
        userUsername = blankToEmpty(userUsername);
        userPasswordHash = blankToEmpty(userPasswordHash);
        userRepositories = blankToEmpty(userRepositories);
        dbWaitSeconds = Math.max(0, Math.min(300, dbWaitSeconds));
    }

    /** Reads the settings through {@code lookup} (for example {@code environment::getProperty}); absent keys give defaults. */
    public static StartupSettings from(Function<String, String> lookup) {
        return new StartupSettings(
                lookup.apply("spring.datasource.url"),
                lookup.apply("spring.datasource.username"),
                lookup.apply("spring.datasource.password"),
                integer(lookup.apply("repoimpact.startup.db-wait-seconds"), DEFAULT_DB_WAIT_SECONDS),
                lookup.apply("repoimpact.github.webhook-secret"),
                lookup.apply("repoimpact.github.token"),
                lookup.apply("repoimpact.github.comments.token"),
                lookup.apply("repoimpact.github.allowed-repositories"),
                lookup.apply("repoimpact.github.api-base-url"),
                bool(lookup.apply("repoimpact.startup.check-github"), true),
                bool(lookup.apply("repoimpact.github.comments.enabled"), false),
                bool(lookup.apply("repoimpact.auto-comment"), false),
                bool(lookup.apply("repoimpact.auto-run-tests"), false),
                bool(lookup.apply("repoimpact.run-tests-on-push"), false),
                bool(lookup.apply("repoimpact.execution.enabled"), false),
                lookup.apply("repoimpact.workspace"),
                lookup.apply("repoimpact.security.users[0].username"),
                lookup.apply("repoimpact.security.users[0].password-hash"),
                lookup.apply("repoimpact.security.users[1].username"),
                lookup.apply("repoimpact.security.users[1].password-hash"),
                lookup.apply("repoimpact.security.users[1].repositories"));
    }

    private static String blankToEmpty(String s) {
        return s == null ? "" : s.trim();
    }

    private static boolean bool(String value, boolean fallback) {
        return value == null || value.isBlank() ? fallback : Boolean.parseBoolean(value.trim());
    }

    private static int integer(String value, int fallback) {
        try {
            return value == null || value.isBlank() ? fallback : Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
