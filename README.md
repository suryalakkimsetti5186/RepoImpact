# RepoImpact
<<<<<<< HEAD

Change impact analysis for Java repositories: which methods, and which tests, may be affected by a commit or pull request.
Java 21, Spring Boot 3.3.5, Maven.

| Phase | What | Doc |
|---|---|---|
| 1–3.6 | parsing, dependency graph, impact analysis, accuracy | `docs/phase-3.6-decisions.md`, `docs/ACCURACY_REPORT.md` |
| 4 | GitHub webhooks, diff, stored reports | `docs/phase-4-github-integration.md` |
| 5 | test impact analysis | `docs/phase-5-test-impact-analysis.md` |
| 6 | authentication and authorization | `docs/phase-6-security.md` |

## Build and test
    mvn clean test
    mvn clean package

## Run
    export REPOIMPACT_DB_PASSWORD=...  GITHUB_WEBHOOK_SECRET=...
    export REPOIMPACT_ADMIN_USERNAME=admin  REPOIMPACT_ADMIN_PASSWORD_HASH='$2a$10$...'   # a BCrypt hash, see docs/phase-6-security.md
    mvn spring-boot:run

All values come from environment variables; `.env.example` lists them with placeholders. Never commit real ones.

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
=======
Automated code change impact analysis and intelligent test selection platform for GitHub repositories.
>>>>>>> a8afb174c745c8401941ceedd5438b72647b7290
