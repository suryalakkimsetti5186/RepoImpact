package com.repoimpact.config;

/** A fully valid configuration that each test changes in one place. */
final class SettingsBuilder {

    static final String HASH = "$2a$10$" + "x".repeat(53);
    static final String TOKEN = "github_pat_TOPSECRETTOKENVALUE0123456789";
    static final String SECRET = "webhook-secret-TOPSECRET-0123456789";
    static final String DB_PASSWORD = "db-TOPSECRET-password";

    String dbUrl = "jdbc:mysql://mysql:3306/repoimpact?connectionTimeZone=UTC&password=" + DB_PASSWORD;
    String dbUser = "repoimpact";
    String dbPassword = DB_PASSWORD;
    int dbWait = 30;
    String webhookSecret = SECRET;
    String token = TOKEN;
    String commentToken = "";
    String repos = "acme/shop";
    String api = "https://api.github.com";
    boolean checkGithub = true;
    boolean comments = false;
    boolean autoComment = false;
    boolean autoRunTests = false;
    boolean runTestsOnPush = false;
    boolean execution = false;
    String workspace = "./workspace";
    String admin = "admin";
    String adminHash = HASH;
    String user = "";
    String userHash = "";
    String userRepos = "";

    StartupSettings build() {
        return new StartupSettings(dbUrl, dbUser, dbPassword, dbWait, webhookSecret, token, commentToken, repos, api,
                checkGithub, comments, autoComment, autoRunTests, runTestsOnPush, execution, workspace,
                admin, adminHash, user, userHash, userRepos);
    }

    static SettingsBuilder valid() {
        return new SettingsBuilder();
    }
}
