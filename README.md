# RepoImpact

Change impact analysis for Java repositories: which methods, and which tests, may be affected by a commit or pull request.
Java 21, Spring Boot 3.3.5, Maven.

| Phase | What | Doc |
|---|---|---|
| 1–3.6 | parsing, dependency graph, impact analysis, accuracy | `docs/phase-3.6-decisions.md`, `docs/ACCURACY_REPORT.md` |
| 4 | GitHub webhooks, diff, stored reports | `docs/phase-4-github-integration.md` |
| 5 | test impact analysis | `docs/phase-5-test-impact-analysis.md` |
| 6 | authentication and authorization | `docs/phase-6-security.md` |
| 7–7.5 | sandboxed test execution, PR comments, workflow, leases, retries, metrics and ops APIs | `docs/phase-7-*.md` |
| 7.6 | integration tests on real MySQL, Docker, multiple instances and processes, GitHub, crash recovery (validation pending) | `docs/phase-7.6-integration.md` |

## Build and test
    mvn clean test
    mvn clean package
    mvn -Pintegration clean verify      # real MySQL (Testcontainers), Docker, two real jars, GitHub: see docs/phase-7.6-integration.md

`mvn clean test` needs no Docker or MySQL. The `-Pintegration` profile needs Docker Desktop (or `REPOIMPACT_IT_MYSQL_URL` for an
external MySQL plus Docker for the sandbox tests); with `-Dit.strict=false` missing infrastructure is skipped with a printed
reason instead of failing. Live GitHub tests need your own test repository and token and are skipped without them.

## Run
    export REPOIMPACT_DB_PASSWORD=...  GITHUB_WEBHOOK_SECRET=...
    export REPOIMPACT_ADMIN_USERNAME=admin  REPOIMPACT_ADMIN_PASSWORD_HASH='$2a$10$...'   # a BCrypt hash, see docs/phase-6-security.md
    mvn spring-boot:run

All values come from environment variables; `.env.example` lists them with placeholders. Never commit real ones.

## Docker deployment (Phase 8)
```
copy .env.example .env          (PowerShell: Copy-Item .env.example .env)
docker compose config --quiet
docker compose up -d --build
curl http://localhost:8080/api/health
```
The application validates its configuration at startup and refuses to start, with an actionable message, if the database, administrator account or webhook secret is not usable. Full guide, troubleshooting and security notes: [docs/phase-8-deployment.md](docs/phase-8-deployment.md). Verification script: `scripts/verify-deployment.cmd` or `.ps1`.

## API (HTTP Basic; GitHub webhooks use their signature instead)
    curl -u admin:PASSWORD http://localhost:8080/api/analyses
    curl -u admin:PASSWORD http://localhost:8080/api/analyses/12
    curl -u admin:PASSWORD "http://localhost:8080/api/analyses/12/test-impact?confidence=HIGH"
    curl -u admin:PASSWORD http://localhost:8080/api/analyses/12/test-impact/summary
    POST /api/webhooks/github          (X-Hub-Signature-256, no login)
    POST /api/analyses/{id}/test-impact/recompute   (ADMIN, needs the CSRF header: see docs/phase-6-security.md)

Roles: `ADMIN` everything; `USER` read access to the repositories granted to that account. Without configured accounts every
protected endpoint answers 401.

## Evaluation
See `evaluation/README.md`.
