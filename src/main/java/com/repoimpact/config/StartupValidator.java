
package com.repoimpact.config;

import com.repoimpact.config.StartupProbes.DbResult;
import com.repoimpact.config.StartupProbes.HttpResult;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Checks the critical configuration before the application accepts any work.
 * Pure logic over StartupSettings and StartupProbes: no Spring, no secrets in any message.
 */
public final class StartupValidator {

    private static final Pattern BCRYPT =
            Pattern.compile("^\\$2[aby]?\\$\\d{2}\\$[./A-Za-z0-9]{53}$");

    private static final Pattern REPOSITORY =
            Pattern.compile("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$");

    private static final int MAX_REPOSITORY_PROBES = 5;
    private static final long DB_RETRY_MILLIS = 2_000;

    private static final String COMPOSE_HINT =
            " If you start RepoImpact with Docker Compose, put the value in single quotes in .env "
                    + "so that the $ characters are kept.";

    private final StartupProbes probes;

    public StartupValidator(StartupProbes probes) {
        this.probes = probes;
    }

    public StartupReport validate(StartupSettings s) {
        List<Finding> out = new ArrayList<>();

        database(s, out);
        admin(s, out);
        webhook(s, out);
        github(s, out);
        features(s, out);
        environment(s, out);

        return new StartupReport(out);
    }

    // ------------------------------------------------------------------------------------------
    // Database

    private void database(StartupSettings s, List<Finding> out) {
        String url = s.dbUrl();

        if (url.isEmpty()) {
            out.add(Finding.error(
                    "DB_URL_MISSING",
                    "No database URL is configured.",
                    "Set REPOIMPACT_DB_URL, for example jdbc:mysql://mysql:3306/repoimpact?connectionTimeZone=UTC"
            ));
            return;
        }

        if (!url.startsWith("jdbc:")) {
            out.add(Finding.error(
                    "DB_URL_INVALID",
                    "The database URL does not start with 'jdbc:'.",
                    "Set REPOIMPACT_DB_URL to a JDBC URL such as jdbc:mysql://localhost:3306/repoimpact"
            ));
            return;
        }

        boolean mysql = url.startsWith("jdbc:mysql:") || url.startsWith("jdbc:mariadb:");
        boolean configurationError = false;

        if (mysql && s.dbUser().isEmpty()) {
            out.add(Finding.error(
                    "DB_USER_MISSING",
                    "No database user is configured.",
                    "Set REPOIMPACT_DB_USER."
            ));
            configurationError = true;
        }

        if (mysql && s.dbPassword().isEmpty()) {
            out.add(Finding.warn(
                    "DB_PASSWORD_EMPTY",
                    "The database password is empty.",
                    "Set REPOIMPACT_DB_PASSWORD unless the database really has no password."
            ));
        }

        if (configurationError) {
            return;
        }

        String where = describe(url);
        DbResult result = probes.connect(url, s.dbUser(), s.dbPassword());

        int waited = 0;

        while (result.kind() == StartupProbes.DbKind.UNREACHABLE
                && waited < s.dbWaitSeconds()) {

            probes.sleep(DB_RETRY_MILLIS);
            waited += (int) (DB_RETRY_MILLIS / 1000);
            result = probes.connect(url, s.dbUser(), s.dbPassword());
        }

        switch (result.kind()) {
            case OK -> out.add(Finding.info(
                    "DB_OK",
                    "Connected to the database " + where + "."
            ));

            case UNREACHABLE -> out.add(Finding.error(
                    "DB_UNREACHABLE",
                    "The database " + where + " cannot be reached"
                            + (waited > 0 ? " (waited " + waited + " s)" : "")
                            + " (" + result.detail() + ").",
                    "Check that the database is running and that the host and port in REPOIMPACT_DB_URL are right. "
                            + "With Docker Compose the host is the service name (mysql), not localhost. "
                            + "Raise REPOIMPACT_STARTUP_DB_WAIT_SECONDS if the database needs longer to start."
            ));

            case AUTH_FAILED -> out.add(Finding.error(
                    "DB_AUTH_FAILED",
                    "The database " + where + " refused the user name or password ("
                            + result.detail() + ").",
                    "Check REPOIMPACT_DB_USER and REPOIMPACT_DB_PASSWORD. An existing database volume keeps the password it was "
                            + "created with: changing it in .env does not change it in the volume."
            ));

            case UNKNOWN_DATABASE -> out.add(Finding.error(
                    "DB_UNKNOWN_DATABASE",
                    "The database named in " + where + " does not exist (" + result.detail() + ").",
                    "Create it, or fix the database name in REPOIMPACT_DB_URL."
            ));

            case DRIVER_MISSING -> out.add(Finding.error(
                    "DB_DRIVER_MISSING",
                    "No JDBC driver is available for the configured URL.",
                    "Use a jdbc:mysql: URL, the only driver in this build."
            ));

            default -> out.add(Finding.error(
                    "DB_CONNECT_FAILED",
                    "The database " + where + " could not be opened (" + result.detail() + ").",
                    "Check REPOIMPACT_DB_URL, REPOIMPACT_DB_USER and the database server log."
            ));
        }
    }

    // ------------------------------------------------------------------------------------------
    // Administrator and users

    private void admin(StartupSettings s, List<Finding> out) {
        boolean hasName = !s.adminUsername().isEmpty();
        boolean hasHash = !s.adminPasswordHash().isEmpty();

        if (!hasName && !hasHash) {
            out.add(Finding.error(
                    "ADMIN_MISSING",
                    "No administrator account is configured, so nobody can log in to the API.",
                    "Set REPOIMPACT_ADMIN_USERNAME and REPOIMPACT_ADMIN_PASSWORD_HASH (a BCrypt hash, never the password). "
                            + "Create the hash as described in docs/phase-6-security.md."
            ));
        } else if (hasName != hasHash) {
            out.add(Finding.error(
                    "ADMIN_INCOMPLETE",
                    "The administrator account is incomplete: "
                            + (hasName ? "the password hash" : "the user name") + " is missing.",
                    "Set both REPOIMPACT_ADMIN_USERNAME and REPOIMPACT_ADMIN_PASSWORD_HASH."
            ));
        } else if (!BCRYPT.matcher(s.adminPasswordHash()).matches()) {
            out.add(Finding.error(
                    "ADMIN_HASH_INVALID",
                    "REPOIMPACT_ADMIN_PASSWORD_HASH is not a BCrypt hash (it must look like $2a$10$... and be 60 characters long).",
                    "Put the BCrypt hash there, not the password." + COMPOSE_HINT
            ));
        }

        boolean hasUser = !s.userUsername().isEmpty();
        boolean hasUserHash = !s.userPasswordHash().isEmpty();

        if (hasUser != hasUserHash) {
            out.add(Finding.error(
                    "USER_INCOMPLETE",
                    "The read-only account is incomplete: "
                            + (hasUser ? "the password hash" : "the user name") + " is missing.",
                    "Set both REPOIMPACT_USER_USERNAME and REPOIMPACT_USER_PASSWORD_HASH, or neither."
            ));
        } else if (hasUser) {
            if (!BCRYPT.matcher(s.userPasswordHash()).matches()) {
                out.add(Finding.error(
                        "USER_HASH_INVALID",
                        "REPOIMPACT_USER_PASSWORD_HASH is not a BCrypt hash.",
                        "Put the BCrypt hash there, not the password." + COMPOSE_HINT
                ));
            }

            if (s.userRepositories().isEmpty()) {
                out.add(Finding.warn(
                        "USER_NO_REPOSITORIES",
                        "The read-only account may not see any repository.",
                        "Set REPOIMPACT_USER_REPOSITORIES to a comma-separated list of owner/name."
                ));
            }

            if (hasName && s.userUsername().equalsIgnoreCase(s.adminUsername())) {
                out.add(Finding.error(
                        "USER_SAME_AS_ADMIN",
                        "The read-only account has the same user name as the administrator.",
                        "Use different user names."
                ));
            }
        }
    }

    // ------------------------------------------------------------------------------------------
    // Webhook

    private void webhook(StartupSettings s, List<Finding> out) {
        List<String> repos = repositories(s.allowedRepositories());

        for (String repo : repos) {
            if (!REPOSITORY.matcher(repo).matches()) {
                out.add(Finding.error(
                        "ALLOWED_REPO_INVALID",
                        "'" + repo + "' in REPOIMPACT_ALLOWED_REPOS is not of the form owner/name.",
                        "Use a comma-separated list such as acme/shop,acme/api."
                ));
            }
        }

        boolean hasSecret = !s.webhookSecret().isBlank();

        if (!repos.isEmpty() && !hasSecret) {
            out.add(Finding.error(
                    "WEBHOOK_SECRET_MISSING",
                    "Repositories are allowed (REPOIMPACT_ALLOWED_REPOS) but GITHUB_WEBHOOK_SECRET is empty, so every webhook would be refused.",
                    "Set GITHUB_WEBHOOK_SECRET to the secret configured on the GitHub webhook (for example openssl rand -hex 32)."
            ));
        } else if (repos.isEmpty() && !hasSecret) {
            out.add(Finding.warn(
                    "WEBHOOK_DISABLED",
                    "Neither a webhook secret nor allowed repositories are configured: GitHub webhooks are not accepted.",
                    "Set GITHUB_WEBHOOK_SECRET and REPOIMPACT_ALLOWED_REPOS to receive GitHub events."
            ));
        } else if (repos.isEmpty()) {
            out.add(Finding.warn(
                    "WEBHOOK_NO_REPOSITORIES",
                    "A webhook secret is set but REPOIMPACT_ALLOWED_REPOS is empty: no repository will be accepted.",
                    "Set REPOIMPACT_ALLOWED_REPOS to a comma-separated list of owner/name."
            ));
        }

        if (hasSecret && s.webhookSecret().length() < 16) {
            out.add(Finding.warn(
                    "WEBHOOK_SECRET_SHORT",
                    "The webhook secret is shorter than 16 characters.",
                    "Use a long random secret, for example openssl rand -hex 32."
            ));
        }
    }

    // ------------------------------------------------------------------------------------------
    // GitHub

    private void github(StartupSettings s, List<Finding> out) {
        List<String> repos = repositories(s.allowedRepositories());

        if (s.commentsEnabled()
                && s.githubToken().isEmpty()
                && s.commentToken().isEmpty()) {
            out.add(Finding.error(
                    "COMMENT_TOKEN_MISSING",
                    "Pull request comments are enabled (REPOIMPACT_COMMENTS_ENABLED) but no token is configured.",
                    "Set GITHUB_COMMENT_TOKEN (or GITHUB_TOKEN) with pull request write permission, or disable comments."
            ));
        }

        if (s.githubToken().isEmpty() && !repos.isEmpty()) {
            out.add(Finding.warn(
                    "GITHUB_TOKEN_EMPTY",
                    "GITHUB_TOKEN is empty: private repositories cannot be cloned and their analyses will fail with an authentication error.",
                    "Set GITHUB_TOKEN (fine-grained, repository scoped, Contents: read) if any allowed repository is private."
            ));
        }

        Map<String, String> tokens = new LinkedHashMap<>();

        if (!s.githubToken().isEmpty()) {
            tokens.put("GITHUB_TOKEN", s.githubToken());
        }

        if (!s.commentToken().isEmpty()
                && !s.commentToken().equals(s.githubToken())) {
            tokens.put("GITHUB_COMMENT_TOKEN", s.commentToken());
        }

        if (tokens.isEmpty()) {
            return;
        }

        String api = s.githubApiBaseUrl().replaceAll("/+$", "");

        if (!api.startsWith("https://") && !isLocal(api)) {
            out.add(Finding.warn(
                    "GITHUB_API_PLAINTEXT",
                    "REPOIMPACT_GITHUB_API_URL does not use https: the token would travel unencrypted.",
                    "Use an https:// URL."
            ));
        }

        if (!s.checkGithub()) {
            out.add(Finding.info(
                    "GITHUB_CHECK_SKIPPED",
                    "The GitHub token check is switched off (REPOIMPACT_STARTUP_CHECK_GITHUB=false): the token was not verified."
            ));
            return;
        }

        tokens.forEach((label, token) ->
                checkToken(label, token, api, repos, out));
    }

    private void checkToken(
            String label,
            String token,
            String api,
            List<String> repos,
            List<Finding> out) {

        HttpResult r;

        try {
            r = probes.get(api + "/user", token);
        } catch (IOException e) {
            out.add(Finding.warn(
                    "GITHUB_UNREACHABLE",
                    "The GitHub API at " + api + " could not be reached, so " + label + " was not verified.",
                    "Check the network and REPOIMPACT_GITHUB_API_URL. Startup continues because GitHub may be briefly unavailable."
            ));
            return;
        }

        int status = r.status();

        if (status == 200) {
            out.add(Finding.info(
                    "GITHUB_TOKEN_OK",
                    label + " was accepted by the GitHub API."
            ));

            int probed = 0;

            for (String repo : repos) {
                if (probed++ >= MAX_REPOSITORY_PROBES
                        || !REPOSITORY.matcher(repo).matches()) {
                    continue;
                }

                repository(label, token, api, repo, out);
            }

        } else if (status == 401) {
            if (r.header("github-authentication-token-expiration") != null) {
                out.add(Finding.error(
                        "GITHUB_TOKEN_EXPIRED",
                        label + " has expired.",
                        "Create a new fine-grained token on GitHub and set " + label + "."
                ));
            } else {
                out.add(Finding.error(
                        "GITHUB_TOKEN_INVALID",
                        label + " was rejected by GitHub: it is invalid, revoked or mistyped.",
                        "Check " + label + " (no spaces or quotes) or create a new token."
                ));
            }

        } else if (status == 403 || status == 429) {
            if ("0".equals(r.header("x-ratelimit-remaining"))
                    || status == 429) {
                out.add(Finding.warn(
                        "GITHUB_RATE_LIMITED",
                        "GitHub's rate limit is exhausted, so " + label + " was not verified.",
                        "Wait and restart, or ignore: the token is not known to be wrong."
                ));
            } else if (r.header("x-github-sso") != null) {
                out.add(Finding.error(
                        "GITHUB_TOKEN_SSO",
                        label + " must be authorised for the organisation's single sign-on.",
                        "Authorise the token for SSO in GitHub's token settings."
                ));
            } else {
                out.add(Finding.error(
                        "GITHUB_TOKEN_FORBIDDEN",
                        label + " was refused (HTTP 403): it lacks permission or the account or organisation blocks it.",
                        "Check the token's permissions: Contents (read) for analysis, Pull requests (read and write) for comments."
                ));
            }

        } else if (status >= 500) {
            out.add(Finding.warn(
                    "GITHUB_UNAVAILABLE",
                    "The GitHub API answered HTTP " + status + ", so " + label + " was not verified.",
                    "Try again later. Startup continues."
            ));

        } else {
            out.add(Finding.warn(
                    "GITHUB_UNEXPECTED_STATUS",
                    "The GitHub API answered HTTP " + status + " to the token check for " + label + ".",
                    "Check REPOIMPACT_GITHUB_API_URL (for GitHub Enterprise Server it ends with /api/v3)."
            ));
        }
    }

    private void repository(
            String label,
            String token,
            String api,
            String repo,
            List<Finding> out) {

        try {
            int status = probes.get(api + "/repos/" + repo, token).status();

            if (status == 200) {
                out.add(Finding.info(
                        "GITHUB_REPOSITORY_ACCESS_OK",
                        label + " can access repository " + repo + "."
                ));

            } else if (status == 404) {
                out.add(Finding.warn(
                        "REPO_NOT_ACCESSIBLE",
                        "With " + label + " the repository " + repo
                                + " was not found: it does not exist or the token is not granted access to it.",
                        "Check the name in REPOIMPACT_ALLOWED_REPOS and the repositories selected for the token."
                ));

            } else if (status == 401 || status == 403) {
                out.add(Finding.warn(
                        "REPO_FORBIDDEN",
                        "With " + label + " access to " + repo
                                + " was refused (HTTP " + status + ").",
                        "Grant the token Contents (read) on that repository."
                ));

            } else {
                out.add(Finding.warn(
                        "GITHUB_REPOSITORY_CHECK_UNEXPECTED",
                        "GitHub returned HTTP " + status + " while checking " + repo + ".",
                        "Check GitHub API availability and token permissions."
                ));
            }

        } catch (IOException e) {
            out.add(Finding.warn(
                    "GITHUB_REPOSITORY_CHECK_FAILED",
                    "Could not verify access to " + repo + ".",
                    "Check network connectivity to the GitHub API."
            ));
        }
    }

    // ------------------------------------------------------------------------------------------
    // Features

    private void features(StartupSettings s, List<Finding> out) {
        if (s.autoComment() && !s.commentsEnabled()) {
            out.add(Finding.warn(
                    "AUTO_COMMENT_WITHOUT_COMMENTS",
                    "REPOIMPACT_AUTO_COMMENT is true but comments are disabled, so it has no effect.",
                    "Set REPOIMPACT_COMMENTS_ENABLED=true or REPOIMPACT_AUTO_COMMENT=false."
            ));
        }

        if ((s.autoRunTests() || s.runTestsOnPush())
                && !s.executionEnabled()) {
            out.add(Finding.warn(
                    "AUTO_RUN_WITHOUT_EXECUTION",
                    "Automatic test runs are requested but test execution is disabled, so nothing will run.",
                    "Set REPOIMPACT_EXECUTION_ENABLED=true (needs a verified Docker sandbox) or switch the automatic runs off."
            ));
        }

        if (s.executionEnabled()) {
            out.add(Finding.warn(
                    "EXECUTION_ENABLED",
                    "Test execution is enabled. It needs a Docker daemon the application can reach and the sandbox image, and it runs repository code in a container.",
                    "Enable it only after the isolation described in docs/phase-7-sandbox.md has been verified. It does not work inside the supplied Compose container."
            ));
        }
    }

    // ------------------------------------------------------------------------------------------
    // Environment

    private void environment(StartupSettings s, List<Finding> out) {
        if (!s.workspace().isEmpty()
                && !probes.workspaceWritable(s.workspace())) {
            out.add(Finding.error(
                    "WORKSPACE_NOT_WRITABLE",
                    "The workspace directory " + s.workspace() + " cannot be created or written.",
                    "Set REPOIMPACT_WORKSPACE to a writable directory (with Docker, a volume owned by the application user)."
            ));
        }

        if (!probes.gitAvailable()) {
            out.add(Finding.error(
                    "GIT_MISSING",
                    "The 'git' command is not available, but RepoImpact uses it to clone repositories.",
                    "Install git and put it on the PATH (the supplied Docker image includes it)."
            ));
        }
    }

    // ------------------------------------------------------------------------------------------
    // Helpers

    private static List<String> repositories(String list) {
        List<String> repos = new ArrayList<>();

        for (String part : list.split(",")) {
            String t = part.trim();

            if (!t.isEmpty()) {
                repos.add(t);
            }
        }

        return repos;
    }

    private static boolean isLocal(String url) {
        return url.startsWith("http://localhost")
                || url.startsWith("http://127.0.0.1")
                || url.startsWith("http://[::1]");
    }

    /**
     * The URL without credentials and without query parameters
     * (which may carry a password).
     */
    static String describe(String url) {
        String t = url;
        int query = t.indexOf('?');

        if (query >= 0) {
            t = t.substring(0, query);
        }

        return t.replaceAll("//[^/@]*@", "//");
    }
}
