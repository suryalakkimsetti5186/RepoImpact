# Phase 6 – Security and authentication

Status: implemented and validated on Maven (JDK 25 `JAVA_HOME`, run by the project owner): `mvn clean test` = 406 tests,
0 failures, 0 errors, 0 skipped, BUILD SUCCESS; `mvn clean package` = BUILD SUCCESS. Not validated: a real browser, a real
MySQL deployment behind TLS, a real GitHub delivery, load or penetration testing.

## Before this phase
There was no Spring Security: no dependency, no filter chain, no accounts. All endpoints were open. Database
credentials, GitHub token and webhook secret were already read from environment variables, so there was no existing
security configuration to extend; this phase adds exactly one (`com.repoimpact.security.SecurityConfig`).

## Architecture
| Piece | Role |
|---|---|
| `SecurityConfig` | the only filter chain: HTTP Basic, stateless, CSRF, URL rules, JSON 401/403, BCrypt, accounts |
| `SecurityProperties` | accounts bound from `repoimpact.security.users[n]` (username, BCrypt hash, roles, repositories) |
| `AnalysisAccess` | repository-level read check, used from `@PreAuthorize` / `@PostFilter` on the controllers |
| `ApiExceptionHandler` | one JSON error shape for 400/403/404/405/415/500 inside Spring MVC; no exception text leaves the server |
| `ApiErrors` | the shared body `{"status":..,"error":..,"message":..}` with fixed messages |
| `HashPassword` | prints a BCrypt hash for the environment variable |

Controllers keep their constructors and contracts. Only annotations were added (`@PreAuthorize`, `@PostFilter`), plus
`AnalysisController.recent` now returns a modifiable copy so the filter can remove entries.

## Rules
| Request | Access |
|---|---|
| `POST /api/webhooks/github` | no login; authenticated by the HMAC-SHA256 signature over the raw body (unchanged), CSRF not applied |
| `GET /api/health` | public (returns a fixed `status/service` object) |
| `GET /api/analyses`, `/api/analyses/**` | ADMIN, or USER limited to granted repositories |
| `POST /api/analyses/**` (recompute) | ADMIN only (URL rule and `@PreAuthorize`) |
| anything else | denied (401 when not logged in, 403 when logged in) |

* **Repository grants** (`repositories` on a USER account): `owner/name`, `owner/*`, or `*`, case-insensitive. Empty means
  none. ADMIN always sees everything. The list endpoint is filtered; a run of another repository answers 403.
  A run id that does not exist answers 404 to every logged-in user (so 403 vs 404 does reveal whether an id exists;
  ids are sequential numbers, so nothing secret is lost).
* **Status codes**: 401 not logged in or wrong credentials (same body for wrong password and unknown user, with
  `WWW-Authenticate: Basic`); 403 wrong role, other repository, or missing CSRF token; 400 bad parameter; 500 unexpected,
  always `Internal server error.` with no detail.

## Decisions
* **HTTP Basic, stateless.** Simple for scripts and CI, no session store, nothing to fixate. Credentials must travel over
  HTTPS (the app does not terminate TLS; put it behind a TLS proxy). No OAuth/JWT: not requested, and it needs an identity provider.
* **BCrypt only.** Hashes are required; plain text, `{noop}` and other schemes make startup fail with a message that does
  not contain the value. `$2a$`, `$2b$`, `$2y$` and an optional `{bcrypt}` prefix are accepted.
* **CSRF stays on** for everything except the webhook. Reason: browsers resend Basic credentials automatically once the user
  has logged in, so a foreign page could otherwise trigger `POST .../recompute`. The token is in the `XSRF-TOKEN`
  cookie (readable by scripts, not HttpOnly) and must be sent back as `X-XSRF-TOKEN`. Command-line clients:
  `GET` any endpoint with `-c jar`, then `POST` with `-b jar -H "X-XSRF-TOKEN: <value>"`.
  CSRF is not applied to the webhook because GitHub is not a browser session and cannot send a token; the signature is its protection.
* **Webhook signature check is unchanged** (`WebhookSignature`, constant-time compare, raw bytes). Security does not read
  the body, so the signature is still computed over exactly what GitHub sent. Delivery idempotency is unchanged.
* **Fail closed.** With no accounts configured every protected endpoint answers 401 and a warning is logged at startup.
* **Error details**: `server.error.include-*` are set to `never`, and the advice never copies exception messages.

## Configuration
See `.env.example`. Nothing sensitive is in source or in `application.properties` (only `${VARIABLE:}` references).
`.env` is in `.gitignore`. Spring does not read `.env` files by itself: export the variables in your shell or service.

| Variable | Meaning |
|---|---|
| `REPOIMPACT_DB_URL`, `REPOIMPACT_DB_USER`, `REPOIMPACT_DB_PASSWORD` | MySQL |
| `GITHUB_WEBHOOK_SECRET` | webhook HMAC secret (without it every delivery is refused with 503) |
| `GITHUB_TOKEN` | optional read-only token for private repositories |
| `REPOIMPACT_ADMIN_USERNAME`, `REPOIMPACT_ADMIN_PASSWORD_HASH` | the ADMIN account |
| `REPOIMPACT_USER_USERNAME`, `REPOIMPACT_USER_PASSWORD_HASH`, `REPOIMPACT_USER_REPOSITORIES` | a USER account and its repositories |

More accounts: add `repoimpact.security.users[2].username=...` etc. in an extra properties file
(`--spring.config.additional-location=file:./accounts.properties`) or as environment variables such as
`REPOIMPACT_SECURITY_USERS_2_USERNAME`, `REPOIMPACT_SECURITY_USERS_2_PASSWORDHASH` (no underscore inside `PASSWORDHASH`),
`REPOIMPACT_SECURITY_USERS_2_ROLES`, `REPOIMPACT_SECURITY_USERS_2_REPOSITORIES`.

### Creating a password hash
* Linux/macOS with Apache `htpasswd`: `htpasswd -bnBC 10 "" 'the-password' | tr -d ':\n'`
* With the project classes (works anywhere with Maven): `mvn -q dependency:build-classpath -Dmdep.outputFile=cp.txt`, then
  `java -cp "target/classes:$(cat cp.txt)" com.repoimpact.security.HashPassword` (Windows: `;` instead of `:` and `type cp.txt`).
  From a terminal it prompts for the password; it prints the hash only.
Hashes contain `$`: single-quote them in bash; in Windows `cmd` use `set REPOIMPACT_ADMIN_PASSWORD_HASH=$2a$10$...` (no quotes).

## Examples
```
# read (replace host and credentials)
curl -u admin:PASSWORD https://repoimpact.example.com/api/analyses
curl -u reader:PASSWORD https://repoimpact.example.com/api/analyses/12/test-impact/summary

# recompute (ADMIN; needs the CSRF cookie and header)
curl -u admin:PASSWORD -c jar.txt -o /dev/null https://repoimpact.example.com/api/analyses
TOKEN=$(awk '$6=="XSRF-TOKEN"{print $7}' jar.txt)
curl -u admin:PASSWORD -b jar.txt -H "X-XSRF-TOKEN: $TOKEN" -X POST https://repoimpact.example.com/api/analyses/12/test-impact/recompute
```
Webhook: configure the same secret in GitHub (Payload URL `https://host/api/webhooks/github`, content type
`application/json`). No account is involved.

## Local development
1. Export `GITHUB_WEBHOOK_SECRET`, the DB variables and an ADMIN hash (see above); start MySQL or use your own instance.
2. `mvn spring-boot:run`, then `curl -u admin:PASSWORD http://localhost:8080/api/analyses`.
3. Plain HTTP is fine on localhost only; never send real credentials over plain HTTP.

## Tests (new in this phase)
* `SecurityConfigTest` (8): hash-only accounts, roles, duplicates, blank entries, no secret in messages.
* `AnalysisAccessTest` (8): exact, owner wildcard, `*`, none, admin, unknown run, anonymous.
* `SecurityIntegrationTest` (29): the real filter chain + method security + error handler in front of the real controllers
  with in-memory stores (MockMvc + spring-security-test): valid/invalid/missing credentials, same body for wrong password and
  unknown user, role rules, repository access by id and in lists, recompute admin-only, default-deny, CSRF required and
  cookie issued, signed/unsigned/malformed/wrong-body webhooks without credentials, duplicate delivery, no secret in
  responses, 400 and 500 bodies without details, security headers, and Phase 4/5 contract spot checks.
Note: `SecurityIntegrationTest` uses a fresh Spring context per test (`@DirtiesContext`). spring-security-test's `csrf()` swaps the
CSRF repository of the shared filter for a session-based one; without isolation, the "cookie is issued" and "no session" checks
failed in the first Maven run for that reason, not because of the application configuration.
Existing Phase 4/5 tests (standalone MockMvc, no security filters) are untouched.
**Results (Maven): 45 new tests pass (8 + 8 + 29). Whole suite 406 = 361 earlier tests + 45 new, none failing, none skipped.**
The first Maven run had 2 failures in `SecurityIntegrationTest` (cookie issued, no session). Cause: test isolation, see the note above.

## Limitations (not done)
* No rate limiting or lockout: Basic auth can be guessed at. Put a limiter in front (proxy/WAF) before exposing it.
* Accounts are static configuration read at start; changing one needs a restart. No password change or user management API.
* No TLS in the app, no audit log of logins, no token/OAuth/SSO, no per-repository write rights (ADMIN only).
* The GitHub token and DB password are only as safe as the process environment; no secret manager integration.
* `GET /api/health` is public by design.
* Webhook protection is signature plus (optional) repository allow-list; there is no GitHub IP allow-list and no replay window
  beyond delivery-id idempotency.
* Not tested against a real browser, a real MySQL or a real GitHub delivery in this phase. This is not a claim of production readiness.
