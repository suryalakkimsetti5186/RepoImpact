# RepoImpact

**Change impact analysis for Java repositories:** identify which methods and tests may be affected by a commit or pull request.

**Tech stack:** Java 21 · Spring Boot 4.2.1 · Maven · MySQL · Docker · GitHub API

## Project phases

| Phase | What | Documentation |
|---|---|---|
| 1–3.6 | Java parsing, dependency graph, change impact analysis and accuracy evaluation | `docs/phase-3.6-decisions.md`, `docs/ACCURACY_REPORT.md` |
| 4 | GitHub webhooks, commit diffs and stored analysis reports | `docs/phase-4-github-integration.md` |
| 5 | Test impact analysis | `docs/phase-5-test-impact-analysis.md` |
| 6 | Authentication and authorization | `docs/phase-6-security.md` |
| 7–7.5 | Sandboxed test execution, PR comments, workflow coordination, leases, recovery, retries, metrics and operations APIs | `docs/phase-7-*.md` |
| 7.6 | Integration testing with MySQL, Docker, multiple instances and GitHub | `docs/phase-7.6-integration.md` |
| 8 | Docker deployment and startup configuration validation | `docs/phase-8-deployment.md` |
| 9 | Deployment hardening, resource limits, log rotation, backup procedures, startup diagnostics and security verification | `docs/phase-9-deployment-hardening.md`, `docs/phase-9-completion-report.md` |

## Build and test

Run the standard regression tests:

```bash
mvn clean test
mvn clean package
```

The standard test suite does not require Docker or MySQL.

For integration tests:

```bash
mvn -Pintegration clean verify
```

The integration profile requires Docker Desktop and the infrastructure described in `docs/phase-7.6-integration.md`. Live GitHub tests require a test repository and credentials.

## Run locally

Configure the required environment variables using `.env.example` as a reference.

Required configuration includes:

- Database connection and password
- GitHub webhook secret
- Administrator username
- Administrator BCrypt password hash

Never commit real credentials or `.env` files.

Run the application:

```bash
mvn spring-boot:run
```

The application validates critical configuration during startup and reports actionable configuration errors.

See `docs/phase-6-security.md` for authentication configuration.

## Docker deployment

Copy the example environment file:

```powershell
Copy-Item .env.example .env
```

Validate and start the Compose deployment:

```powershell
docker compose config --quiet
docker compose up -d --build
```

Check application health:

```powershell
curl.exe http://localhost:8080/api/health
```

Deployment documentation:

- `docs/phase-8-deployment.md`
- `docs/phase-9-deployment-hardening.md`

### Deployment hardening

Phase 9 includes:

- Application and MySQL container resource limits.
- Configurable container log rotation.
- Secret-safe application logging.
- Database backup and restore verification scripts.
- Startup configuration and failure diagnostics.
- Optional read-only application filesystem configuration.
- Trivy image vulnerability scanning.

The read-only filesystem configuration is opt-in. The vulnerability scan and several operational verification procedures are still awaiting environment validation. Do not interpret the project as vulnerability-free.

See `docs/phase-9-completion-report.md` for the exact validation status.

## API

Protected API endpoints use HTTP Basic authentication.

```http
GET /api/analyses
GET /api/analyses/{id}
GET /api/analyses/{id}/test-impact?confidence=HIGH
GET /api/analyses/{id}/test-impact/summary
POST /api/analyses/{id}/test-impact/recompute
POST /api/webhooks/github
```

GitHub webhooks use HMAC signature verification rather than HTTP Basic authentication.

The recompute endpoint requires ADMIN authorization and the CSRF header configured by the security implementation.

### Roles

- **ADMIN:** administrative access.
- **USER:** read access to repositories granted to that account.

Protected endpoints return HTTP 401 when authentication is not configured or credentials are invalid.

## Evaluation

See `evaluation/README.md` for evaluation methodology and scenarios.

The Phase 9 local impact-quality scenario reported:

- True positives: 5
- False positives: 0
- False negatives: 0
- Precision: 1.0
- Recall: 1.0

This result is from one small local scenario and should not be interpreted as a general accuracy guarantee.

## Current validation status

The Phase 9 regression suite passed on the project owner's Maven environment:

- 1,460 tests executed
- 0 failures
- 0 errors
- 1 skipped

Some live operational checks remain pending, including public GitHub webhook delivery, startup failure-code verification, read-only filesystem execution, and a completed Trivy scan.

See `docs/phase-9-completion-report.md` for the evidence and limitations.

## Security defaults

- Test execution is disabled by default.
- PR comments are disabled by default.
- Docker socket is not mounted.
- MySQL port is not published by default.
- Webhook HMAC verification, authentication and CSRF protection are retained.