# Phase 8: deployment packaging and startup validation

Status: implemented; **Docker image build, Compose startup with MySQL and the live health check have not been executed by the author** (the development sandbox has no Docker). Run `scripts/verify-deployment.cmd` or `.ps1` to verify them on your machine, and see "Validation evidence" in the completion report.

## What is in the package
| File | Purpose |
|---|---|
| `Dockerfile` | Multi-stage build (Maven, Java 21) to `eclipse-temurin:21-jre`; includes `git`; runs as non-root user `repoimpact` (uid 10001); `EXPOSE 8080`; `HEALTHCHECK` on `/api/health` |
| `docker-compose.yml` | `app` + `mysql:8.4`; named volumes `mysql-data` and `workspace`; MySQL health check; app waits for `service_healthy`; `restart: unless-stopped`; MySQL port **not** published; Docker socket **not** mounted; test execution forced off |
| `.env.example` | Every setting, marked REQUIRED or OPTIONAL, placeholders only |
| `scripts/verify-deployment.cmd` / `.ps1` | config, build, up, health, MySQL ping |

## Quick start (Windows)
1. Install Docker Desktop and start it (`docker info` must print a `Server:` section).
2. Create the config file.
   - CMD: `copy .env.example .env`
   - PowerShell: `Copy-Item .env.example .env`
3. Edit `.env` (Notepad). Fill in the REQUIRED values:
   - `MYSQL_ROOT_PASSWORD`, `REPOIMPACT_DB_USER`, `REPOIMPACT_DB_PASSWORD` (choose any strong values).
   - `REPOIMPACT_ADMIN_USERNAME` and `REPOIMPACT_ADMIN_PASSWORD_HASH`: a **BCrypt hash**, not the password (see `docs/phase-6-security.md`). Keep the **single quotes** around it, because it contains `$`.
   - `GITHUB_WEBHOOK_SECRET` and `REPOIMPACT_ALLOWED_REPOS` when you want webhooks.
4. Check and start:
   - `docker compose config --quiet`
   - `docker compose up -d --build`
   - CMD: `curl http://localhost:8080/api/health`   PowerShell: `Invoke-RestMethod http://localhost:8080/api/health`
5. Logs: `docker compose logs app`. Stop: `docker compose down` (add `-v` to delete the database and workspace volumes).

## Startup validation
The application checks its configuration **before** the database pool and the web server start (a Spring `EnvironmentPostProcessor`). Every problem is reported together, each with an action; secrets are never printed. If any check is an error, the process exits and no web server exists, so nothing can report healthy. `/api/health` also answers `503 unhealthy` if the recorded startup state is anything but `VALIDATED`.

| Check | Error (startup fails) | Warning (startup continues) |
|---|---|---|
| Database | URL missing/not JDBC, user missing, unreachable after the wait (`REPOIMPACT_STARTUP_DB_WAIT_SECONDS`, default 30), wrong credentials, unknown database, driver missing | empty password |
| Administrator | missing, only half set, hash is not BCrypt (explains the Compose `$` quoting trap) | |
| Read-only user | half set, invalid hash, same name as admin | no repositories |
| Webhook | secret missing while `REPOIMPACT_ALLOWED_REPOS` is set; malformed repo entry | secret missing and no repos (webhooks disabled); no repos; secret shorter than 16 |
| GitHub token | 401 invalid or expired; 403 forbidden or SSO not authorised; comments enabled with no token | GitHub unreachable, rate limited, 5xx; repo not visible to the token; plain-http API URL; no token while repos are allow-listed |
| Features | | auto-comment without comments; auto-run without execution; execution enabled |
| Environment | workspace not writable; `git` not installed | |

The database, administrator, webhook, workspace and git checks **cannot be switched off**. Only the network calls to GitHub can be: `REPOIMPACT_STARTUP_CHECK_GITHUB=false`. The GitHub check is skipped automatically when no token is configured, and GitHub being down never prevents startup.

## GitHub token
Needs for the allow-listed repositories: Metadata read, **Contents read** (clone). Pull request comments additionally need Pull requests (or Issues) write on the comment token. The startup check calls `GET /user` and `GET /repos/{owner}/{repo}`. Use a fine-grained token limited to the repositories you analyse, and revoke any token that was ever pasted into a chat, log or commit.

## Webhooks
GitHub must reach `POST /api/webhooks/github` over a public HTTPS URL (a reverse proxy, a tunnel, or a hosted server). The secret in GitHub must equal `GITHUB_WEBHOOK_SECRET`. Content type `application/json`. A missing secret makes every webhook be refused. The webhook round trip was never tested against real GitHub.

## Security notes
- Test execution is disabled by default and Compose forces it off. It needs Docker isolation, which this Compose file deliberately does not provide: the Docker socket is never mounted into the application.
- The container runs as non-root; only port 8080 is published; MySQL is reachable only on the Compose network.
- `.env` is git-ignored and excluded from the image build context.

## Troubleshooting
| Symptom | Cause and fix |
|---|---|
| `required variable ... is missing` from compose | the named variable is not in `.env` |
| `DB_AUTH_FAILED` after changing the DB password | MySQL only reads the password when the data directory is created. `docker compose down -v` (deletes data) or change the user's password inside MySQL |
| `ADMIN_HASH_INVALID` | a plain password was used, or the single quotes around the hash are missing |
| `DB_UNREACHABLE` in plain `java -jar` | the URL still says `localhost`/`mysql`; start MySQL or fix the URL |
| container restarts repeatedly | `docker compose logs app`: the validation block names each problem |
| `GITHUB_TOKEN_SSO` | authorise the token for the organisation (Configure SSO) |
| port 8080 busy | set `REPOIMPACT_HTTP_PORT=8081` in `.env` |

## Tests added in Phase 8
`StartupSettingsTest`, `StartupValidatorTest` (55 tests, scripted probes, no network), `SystemProbesTest`, `SystemProbesDatabaseTest` (H2 and a closed port), `StartupEnvironmentPostProcessorTest` (real `StandardEnvironment` and H2), `HealthControllerTest`, `DeploymentFilesTest` (static checks of the Dockerfile, Compose and `.env.example`). None needs real GitHub credentials, Docker or MySQL.
