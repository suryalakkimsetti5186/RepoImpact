package com.repoimpact.config;

import com.repoimpact.config.StartupProbes.DbKind;
import com.repoimpact.config.StartupProbes.DbResult;
import com.repoimpact.config.StartupProbes.HttpResult;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StartupValidatorTest {

    private final FakeProbes probes = new FakeProbes();

    private StartupReport run(SettingsBuilder b) {
        return new StartupValidator(probes).validate(b.build());
    }

    private static void assertCode(StartupReport r, String code, Finding.Severity severity) {
        assertTrue(r.findings().stream().anyMatch(f -> f.code().equals(code) && f.severity() == severity),
                "expected " + severity + " " + code + " in:\n" + r.render());
    }

    private static void assertNoCode(StartupReport r, String code) {
        assertFalse(r.has(code), "unexpected " + code + " in:\n" + r.render());
    }

    private static void assertNoSecretsIn(StartupReport r) {
        String all = r.render();
        assertFalse(all.contains(SettingsBuilder.TOKEN), "token leaked:\n" + all);
        assertFalse(all.contains(SettingsBuilder.SECRET), "webhook secret leaked:\n" + all);
        assertFalse(all.contains(SettingsBuilder.DB_PASSWORD), "database password leaked:\n" + all);
        assertFalse(all.contains(SettingsBuilder.HASH), "password hash leaked:\n" + all);
    }

    // ------------------------------------------------------------------------------------------ the happy path

    @Test
    void aCompleteConfigurationHasNeitherErrorsNorWarnings() {
        StartupReport r = run(SettingsBuilder.valid());
        assertTrue(r.errors().isEmpty(), r.render());
        assertTrue(r.warnings().isEmpty(), r.render());
        assertCode(r, "DB_OK", Finding.Severity.INFO);
        assertCode(r, "GITHUB_TOKEN_OK", Finding.Severity.INFO);
        assertNoSecretsIn(r);
    }

    @Test
    void everyProblemIsReportedAtOnceNotOnlyTheFirst() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.dbUrl = "";
        b.admin = "";
        b.adminHash = "";
        b.webhookSecret = "";
        probes.gitAvailable = false;
        StartupReport r = run(b);
        assertCode(r, "DB_URL_MISSING", Finding.Severity.ERROR);
        assertCode(r, "ADMIN_MISSING", Finding.Severity.ERROR);
        assertCode(r, "WEBHOOK_SECRET_MISSING", Finding.Severity.ERROR);
        assertCode(r, "GIT_MISSING", Finding.Severity.ERROR);
        assertEquals(4, r.errors().size(), r.render());
        assertTrue(new StartupValidationException(r).getMessage().contains("4 configuration error(s)"));
    }

    @Test
    void everyErrorCarriesAnAction() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.dbUrl = "";
        b.admin = "";
        b.adminHash = "";
        for (Finding f : run(b).errors()) {
            assertFalse(f.action().isBlank(), f.code() + " has no action");
        }
    }

    // ------------------------------------------------------------------------------------------ database

    @Test
    void aMissingDatabaseUrlIsAnErrorAndNoConnectionIsTried() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.dbUrl = "  ";
        assertCode(run(b), "DB_URL_MISSING", Finding.Severity.ERROR);
        assertTrue(probes.dbCalls.isEmpty());
    }

    @Test
    void aUrlThatIsNotJdbcIsAnError() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.dbUrl = "mysql://localhost/x";
        assertCode(run(b), "DB_URL_INVALID", Finding.Severity.ERROR);
        assertTrue(probes.dbCalls.isEmpty());
    }

    @Test
    void aMissingMysqlUserIsAnErrorAndNoConnectionIsTried() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.dbUser = "";
        assertCode(run(b), "DB_USER_MISSING", Finding.Severity.ERROR);
        assertTrue(probes.dbCalls.isEmpty());
    }

    @Test
    void anEmptyMysqlPasswordIsOnlyAWarning() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.dbPassword = "";
        StartupReport r = run(b);
        assertCode(r, "DB_PASSWORD_EMPTY", Finding.Severity.WARN);
        assertFalse(r.hasErrors(), r.render());
    }

    @Test
    void anotherDatabaseKindNeedsNoUser() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.dbUrl = "jdbc:h2:mem:x";
        b.dbUser = "";
        b.dbPassword = "";
        StartupReport r = run(b);
        assertFalse(r.hasErrors(), r.render());
        assertNoCode(r, "DB_PASSWORD_EMPTY");
    }

    @Test
    void anUnreachableDatabaseIsRetriedUntilTheWaitIsOverThenReported() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.dbWait = 6;
        probes.dbDefault = new DbResult(DbKind.UNREACHABLE, "SQLState 08S01, code 0");
        StartupReport r = run(b);
        assertCode(r, "DB_UNREACHABLE", Finding.Severity.ERROR);
        assertEquals(4, probes.dbCalls.size(), "one try plus one every 2 s for 6 s");
        assertEquals(3, probes.sleeps.size());
        assertTrue(r.errors().get(0).message().contains("waited 6 s"), r.render());
    }

    @Test
    void aDatabaseThatComesUpDuringTheWaitIsAccepted() {
        probes.dbResults.add(new DbResult(DbKind.UNREACHABLE, "x"));
        probes.dbResults.add(new DbResult(DbKind.UNREACHABLE, "x"));
        StartupReport r = run(SettingsBuilder.valid());
        assertFalse(r.hasErrors(), r.render());
        assertEquals(3, probes.dbCalls.size());
        assertCode(r, "DB_OK", Finding.Severity.INFO);
    }

    @Test
    void withNoWaitConfiguredAnUnreachableDatabaseFailsAtOnce() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.dbWait = 0;
        probes.dbDefault = new DbResult(DbKind.UNREACHABLE, "x");
        run(b);
        assertEquals(1, probes.dbCalls.size());
        assertTrue(probes.sleeps.isEmpty());
    }

    @Test
    void wrongCredentialsAreNotRetriedAndAreExplained() {
        probes.dbDefault = new DbResult(DbKind.AUTH_FAILED, "SQLState 28000, code 1045");
        StartupReport r = run(SettingsBuilder.valid());
        assertCode(r, "DB_AUTH_FAILED", Finding.Severity.ERROR);
        assertEquals(1, probes.dbCalls.size());
        assertTrue(r.errors().get(0).action().contains("volume"), "the stale-volume password trap is explained");
    }

    @Test
    void anUnknownDatabaseDriverAndOtherFailuresAreNamed() {
        probes.dbDefault = new DbResult(DbKind.UNKNOWN_DATABASE, "code 1049");
        assertCode(run(SettingsBuilder.valid()), "DB_UNKNOWN_DATABASE", Finding.Severity.ERROR);
        probes.dbDefault = new DbResult(DbKind.DRIVER_MISSING, "x");
        assertCode(run(SettingsBuilder.valid()), "DB_DRIVER_MISSING", Finding.Severity.ERROR);
        probes.dbDefault = new DbResult(DbKind.OTHER, "x");
        assertCode(run(SettingsBuilder.valid()), "DB_CONNECT_FAILED", Finding.Severity.ERROR);
    }

    @Test
    void databaseMessagesNeverContainThePasswordOrTheQueryString() {
        for (DbKind kind : DbKind.values()) {
            probes.dbDefault = new DbResult(kind, "SQLState 08S01, code 0");
            assertNoSecretsIn(run(SettingsBuilder.valid()));
        }
        assertEquals("jdbc:mysql://db:3306/x", StartupValidator.describe("jdbc:mysql://user:pw@db:3306/x?password=pw&a=b"));
    }

    @Test
    void theDatabaseCheckCannotBeSwitchedOffByTheGitHubSwitch() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.checkGithub = false;
        b.dbUrl = "";
        assertCode(run(b), "DB_URL_MISSING", Finding.Severity.ERROR);
        SettingsBuilder c = SettingsBuilder.valid();
        c.checkGithub = false;
        probes.dbDefault = new DbResult(DbKind.AUTH_FAILED, "x");
        assertCode(run(c), "DB_AUTH_FAILED", Finding.Severity.ERROR);
    }

    // ------------------------------------------------------------------------------------------ administrator

    @Test
    void withoutAnAdministratorNobodyCanLogInAndStartupFails() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.admin = "";
        b.adminHash = "";
        StartupReport r = run(b);
        assertCode(r, "ADMIN_MISSING", Finding.Severity.ERROR);
        assertTrue(r.errors().get(0).action().contains("REPOIMPACT_ADMIN_PASSWORD_HASH"));
    }

    @Test
    void halfAnAdministratorIsAnError() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.adminHash = "";
        assertCode(run(b), "ADMIN_INCOMPLETE", Finding.Severity.ERROR);
        SettingsBuilder c = SettingsBuilder.valid();
        c.admin = "";
        assertCode(run(c), "ADMIN_INCOMPLETE", Finding.Severity.ERROR);
    }

    @Test
    void aPlainPasswordInPlaceOfTheHashIsRejectedWithoutEchoingIt() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.adminHash = "hunter2-my-real-password";
        StartupReport r = run(b);
        assertCode(r, "ADMIN_HASH_INVALID", Finding.Severity.ERROR);
        assertFalse(r.render().contains("hunter2"), r.render());
        assertTrue(r.errors().get(0).action().contains("single quotes"), "the Compose $ trap is explained");
    }

    @Test
    void aTruncatedHashIsRejected() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.adminHash = "$2a$10$tooshort";
        assertCode(run(b), "ADMIN_HASH_INVALID", Finding.Severity.ERROR);
    }

    @Test
    void theReadOnlyAccountIsOptionalButMustBeComplete() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.user = "reader";
        assertCode(run(b), "USER_INCOMPLETE", Finding.Severity.ERROR);
        SettingsBuilder c = SettingsBuilder.valid();
        c.userHash = SettingsBuilder.HASH;
        assertCode(run(c), "USER_INCOMPLETE", Finding.Severity.ERROR);
        assertFalse(run(SettingsBuilder.valid()).has("USER_INCOMPLETE"));
    }

    @Test
    void aReadOnlyAccountNeedsABcryptHashRepositoriesAndItsOwnName() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.user = "reader";
        b.userHash = "plain";
        assertCode(run(b), "USER_HASH_INVALID", Finding.Severity.ERROR);
        SettingsBuilder c = SettingsBuilder.valid();
        c.user = "reader";
        c.userHash = SettingsBuilder.HASH;
        StartupReport r = run(c);
        assertCode(r, "USER_NO_REPOSITORIES", Finding.Severity.WARN);
        assertFalse(r.hasErrors(), r.render());
        SettingsBuilder d = SettingsBuilder.valid();
        d.user = "ADMIN";
        d.userHash = SettingsBuilder.HASH;
        assertCode(run(d), "USER_SAME_AS_ADMIN", Finding.Severity.ERROR);
    }

    // ------------------------------------------------------------------------------------------ webhook

    @Test
    void allowedRepositoriesWithoutASecretStopTheStartup() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.webhookSecret = "";
        StartupReport r = run(b);
        assertCode(r, "WEBHOOK_SECRET_MISSING", Finding.Severity.ERROR);
        assertNoCode(r, "WEBHOOK_DISABLED");
    }

    @Test
    void aBlankSecretCountsAsMissing() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.webhookSecret = "   ";
        assertCode(run(b), "WEBHOOK_SECRET_MISSING", Finding.Severity.ERROR);
    }

    @Test
    void noSecretAndNoRepositoriesIsAWarningNotAnError() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.webhookSecret = "";
        b.repos = "";
        b.token = "";
        StartupReport r = run(b);
        assertCode(r, "WEBHOOK_DISABLED", Finding.Severity.WARN);
        assertFalse(r.hasErrors(), r.render());
    }

    @Test
    void aSecretWithoutRepositoriesWarnsThatNothingWillBeAccepted() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.repos = "";
        StartupReport r = run(b);
        assertCode(r, "WEBHOOK_NO_REPOSITORIES", Finding.Severity.WARN);
        assertFalse(r.hasErrors(), r.render());
    }

    @Test
    void aShortSecretIsWarnedAboutButNeverPrinted() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.webhookSecret = "short-one";
        StartupReport r = run(b);
        assertCode(r, "WEBHOOK_SECRET_SHORT", Finding.Severity.WARN);
        assertFalse(r.render().contains("short-one"), r.render());
    }

    @Test
    void aMalformedRepositoryEntryIsAnError() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.repos = "acme/shop, not-a-repo ,https://github.com/a/b";
        StartupReport r = run(b);
        assertEquals(2, r.errors().stream().filter(f -> f.code().equals("ALLOWED_REPO_INVALID")).count(), r.render());
    }

    // ------------------------------------------------------------------------------------------ GitHub token

    @Test
    void theTokenIsCheckedAgainstTheUserEndpointAndTheAllowedRepositories() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.repos = "acme/shop,acme/api";
        run(b);
        assertEquals(List.of("https://api.github.com/user", "https://api.github.com/repos/acme/shop",
                "https://api.github.com/repos/acme/api"), probes.httpCalls);
        assertTrue(probes.httpTokens.stream().allMatch(SettingsBuilder.TOKEN::equals));
    }

    @Test
    void aTrailingSlashOnTheApiUrlIsHandled() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.api = "https://ghe.example.com/api/v3//";
        run(b);
        assertEquals("https://ghe.example.com/api/v3/user", probes.httpCalls.get(0));
    }

    @Test
    void anInvalidTokenIsAnErrorThatNamesTheVariable() {
        probes.http.put("https://api.github.com/user", new HttpResult(401, Map.of()));
        StartupReport r = run(SettingsBuilder.valid());
        assertCode(r, "GITHUB_TOKEN_INVALID", Finding.Severity.ERROR);
        assertTrue(r.errors().get(0).message().contains("GITHUB_TOKEN"));
        assertNoSecretsIn(r);
    }

    @Test
    void anExpiredTokenIsToldApartFromAnInvalidOne() {
        probes.http.put("https://api.github.com/user",
                new HttpResult(401, Map.of("github-authentication-token-expiration", "2026-01-01 00:00:00 UTC")));
        StartupReport r = run(SettingsBuilder.valid());
        assertCode(r, "GITHUB_TOKEN_EXPIRED", Finding.Severity.ERROR);
        assertNoCode(r, "GITHUB_TOKEN_INVALID");
    }

    @Test
    void aForbiddenTokenIsAnErrorWithThePermissionsToCheck() {
        probes.http.put("https://api.github.com/user", new HttpResult(403, Map.of()));
        StartupReport r = run(SettingsBuilder.valid());
        assertCode(r, "GITHUB_TOKEN_FORBIDDEN", Finding.Severity.ERROR);
        assertTrue(r.errors().get(0).action().contains("Contents"));
    }

    @Test
    void aTokenThatNeedsSsoIsToldApart() {
        probes.http.put("https://api.github.com/user", new HttpResult(403, Map.of("x-github-sso", "required; url=https://x")));
        assertCode(run(SettingsBuilder.valid()), "GITHUB_TOKEN_SSO", Finding.Severity.ERROR);
    }

    @Test
    void anExhaustedRateLimitIsNotMistakenForABadToken() {
        probes.http.put("https://api.github.com/user", new HttpResult(403, Map.of("x-ratelimit-remaining", "0")));
        StartupReport r = run(SettingsBuilder.valid());
        assertCode(r, "GITHUB_RATE_LIMITED", Finding.Severity.WARN);
        assertFalse(r.hasErrors(), r.render());
        probes.http.put("https://api.github.com/user", new HttpResult(429, Map.of()));
        assertFalse(run(SettingsBuilder.valid()).hasErrors());
    }

    @Test
    void aGitHubOutageOrNetworkFailureDoesNotStopTheStartup() {
        probes.http.put("https://api.github.com/user", new HttpResult(503, Map.of()));
        StartupReport r = run(SettingsBuilder.valid());
        assertCode(r, "GITHUB_UNAVAILABLE", Finding.Severity.WARN);
        assertFalse(r.hasErrors(), r.render());
        probes.httpFailures.put("https://api.github.com/user", new IOException("no route"));
        StartupReport n = run(SettingsBuilder.valid());
        assertCode(n, "GITHUB_UNREACHABLE", Finding.Severity.WARN);
        assertFalse(n.hasErrors(), n.render());
    }

    @Test
    void anUnexpectedStatusPointsAtTheApiUrl() {
        probes.http.put("https://api.github.com/user", new HttpResult(404, Map.of()));
        StartupReport r = run(SettingsBuilder.valid());
        assertCode(r, "GITHUB_UNEXPECTED_STATUS", Finding.Severity.WARN);
        assertTrue(r.warnings().get(0).action().contains("REPOIMPACT_GITHUB_API_URL"));
    }

    @Test
    void aRepositoryTheTokenCannotSeeIsAWarning() {
        probes.http.put("https://api.github.com/repos/acme/shop", new HttpResult(404, Map.of()));
        StartupReport r = run(SettingsBuilder.valid());
        assertCode(r, "REPO_NOT_ACCESSIBLE", Finding.Severity.WARN);
        assertFalse(r.hasErrors(), r.render());
        probes.http.put("https://api.github.com/repos/acme/shop", new HttpResult(403, Map.of()));
        assertCode(run(SettingsBuilder.valid()), "REPO_FORBIDDEN", Finding.Severity.WARN);
    }

    @Test
    void atMostFiveRepositoriesAreProbed() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.repos = "a/1,a/2,a/3,a/4,a/5,a/6,a/7";
        run(b);
        assertEquals(1 + 5, probes.httpCalls.size());
    }

    @Test
    void withTheGitHubCheckSwitchedOffNoRequestIsMadeAndTheSkipIsReported() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.checkGithub = false;
        StartupReport r = run(b);
        assertTrue(probes.httpCalls.isEmpty());
        assertCode(r, "GITHUB_CHECK_SKIPPED", Finding.Severity.INFO);
        assertFalse(r.hasErrors(), r.render());
    }

    @Test
    void withoutAnyTokenNoRequestIsMade() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.token = "";
        run(b);
        assertTrue(probes.httpCalls.isEmpty(), "disabled GitHub integration must not call GitHub");
    }

    @Test
    void aMissingTokenForAllowedRepositoriesIsAWarningAboutPrivateRepositories() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.token = "";
        StartupReport r = run(b);
        assertCode(r, "GITHUB_TOKEN_EMPTY", Finding.Severity.WARN);
        assertFalse(r.hasErrors(), r.render());
    }

    @Test
    void enabledCommentsWithoutAnyTokenAreAnError() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.comments = true;
        b.token = "";
        assertCode(run(b), "COMMENT_TOKEN_MISSING", Finding.Severity.ERROR);
    }

    @Test
    void theCommentTokenAloneSatisfiesEnabledCommentsAndIsChecked() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.comments = true;
        b.token = "";
        b.commentToken = "comment-token-VALUE";
        StartupReport r = run(b);
        assertNoCode(r, "COMMENT_TOKEN_MISSING");
        assertEquals("comment-token-VALUE", probes.httpTokens.get(0));
    }

    @Test
    void aDifferentCommentTokenIsCheckedOnItsOwnAndASharedOneOnlyOnce() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.commentToken = "other-comment-token";
        b.repos = "";
        run(b);
        assertEquals(List.of(SettingsBuilder.TOKEN, "other-comment-token"), probes.httpTokens);
        probes.httpCalls.clear();
        probes.httpTokens.clear();
        SettingsBuilder same = SettingsBuilder.valid();
        same.commentToken = SettingsBuilder.TOKEN;
        same.repos = "";
        run(same);
        assertEquals(1, probes.httpCalls.size());
    }

    @Test
    void aBadCommentTokenIsReportedUnderItsOwnName() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.commentToken = "other-comment-token";
        b.repos = "";
        probes.http.put("https://api.github.com/user", new HttpResult(200, Map.of()));
        // the fake answers the same for both tokens, so make the second call fail
        probes.httpFailures.clear();
        FakeProbes picky = new FakeProbes() {
            @Override
            public HttpResult get(String url, String bearerToken) throws IOException {
                return bearerToken.equals("other-comment-token") ? new HttpResult(401, Map.of()) : super.get(url, bearerToken);
            }
        };
        StartupReport r = new StartupValidator(picky).validate(b.build());
        assertTrue(r.errors().get(0).message().contains("GITHUB_COMMENT_TOKEN"), r.render());
    }

    @Test
    void aPlainHttpApiUrlWarnsButALocalOneDoesNot() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.api = "http://ghe.example.com/api/v3";
        assertCode(run(b), "GITHUB_API_PLAINTEXT", Finding.Severity.WARN);
        SettingsBuilder local = SettingsBuilder.valid();
        local.api = "http://localhost:9999";
        assertNoCode(run(local), "GITHUB_API_PLAINTEXT");
    }

    @Test
    void noTokenValueAppearsInAnyMessageWhateverGitHubAnswers() {
        for (int status : new int[]{200, 401, 403, 404, 429, 500}) {
            probes.http.put("https://api.github.com/user", new HttpResult(status, Map.of()));
            assertNoSecretsIn(run(SettingsBuilder.valid()));
        }
        probes.httpFailures.put("https://api.github.com/user", new IOException("boom " + SettingsBuilder.TOKEN));
        assertNoSecretsIn(run(SettingsBuilder.valid()));
    }

    // ------------------------------------------------------------------------------------------ features

    @Test
    void defaultFeatureFlagsProduceNoFeatureWarnings() {
        StartupReport r = run(SettingsBuilder.valid());
        assertNoCode(r, "AUTO_COMMENT_WITHOUT_COMMENTS");
        assertNoCode(r, "AUTO_RUN_WITHOUT_EXECUTION");
        assertNoCode(r, "EXECUTION_ENABLED");
    }

    @Test
    void autoCommentWithoutCommentsWarns() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.autoComment = true;
        StartupReport r = run(b);
        assertCode(r, "AUTO_COMMENT_WITHOUT_COMMENTS", Finding.Severity.WARN);
        assertFalse(r.hasErrors(), r.render());
    }

    @Test
    void automaticTestRunsWithoutExecutionWarn() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.autoRunTests = true;
        assertCode(run(b), "AUTO_RUN_WITHOUT_EXECUTION", Finding.Severity.WARN);
        SettingsBuilder c = SettingsBuilder.valid();
        c.runTestsOnPush = true;
        assertCode(run(c), "AUTO_RUN_WITHOUT_EXECUTION", Finding.Severity.WARN);
    }

    @Test
    void enablingExecutionWarnsAboutTheSandboxRequirementButStartsAnyway() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.execution = true;
        b.autoRunTests = true;
        StartupReport r = run(b);
        assertCode(r, "EXECUTION_ENABLED", Finding.Severity.WARN);
        assertNoCode(r, "AUTO_RUN_WITHOUT_EXECUTION");
        assertFalse(r.hasErrors(), r.render());
    }

    // ------------------------------------------------------------------------------------------ environment

    @Test
    void anUnwritableWorkspaceIsAnError() {
        probes.workspaceWritable = false;
        assertCode(run(SettingsBuilder.valid()), "WORKSPACE_NOT_WRITABLE", Finding.Severity.ERROR);
    }

    @Test
    void aMissingGitCommandIsAnError() {
        probes.gitAvailable = false;
        assertCode(run(SettingsBuilder.valid()), "GIT_MISSING", Finding.Severity.ERROR);
    }

    @Test
    void anEmptyWorkspaceSettingIsNotProbed() {
        probes.workspaceWritable = false;
        SettingsBuilder b = SettingsBuilder.valid();
        b.workspace = "";
        assertNoCode(run(b), "WORKSPACE_NOT_WRITABLE");
    }

    @Test
    void theReportRendersSeverityCodeAndAction() {
        SettingsBuilder b = SettingsBuilder.valid();
        b.admin = "";
        b.adminHash = "";
        String text = run(b).render();
        assertTrue(text.contains("[ERROR] ADMIN_MISSING:"), text);
        assertTrue(text.contains("Action:"), text);
    }
}
