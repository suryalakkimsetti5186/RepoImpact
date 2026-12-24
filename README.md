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
**Automated Code Change Impact Analysis and Test Selection Platform for Java Repositories**

RepoImpact analyzes code changes in Java repositories to identify potentially affected methods, dependencies, and tests before changes are merged. It integrates with GitHub workflows to automate impact analysis, test selection, and reporting.

## Key Features

- Java source-code parsing and method-level dependency analysis.
- Change detection using Git commits and Pull Requests.
- Dependency graph construction and impact propagation.
- Test impact analysis and relevant test selection.
- GitHub webhook integration and automated reporting.
- Authentication and role-based authorization.
- Pipeline orchestration and workflow lifecycle management.
- Webhook idempotency and execution recovery.
- JDBC persistence and database schema upgrades.
- Configurable test execution and Pull Request comments.

## Project Progress

| Phase | Implementation |
|---|---|
| Phases 1–3.6 | Parsing, dependency graph, impact analysis and accuracy evaluation |
| Phase 4 | GitHub webhooks, diff analysis and stored reports |
| Phase 5 | Test impact analysis |
| Phase 6 | Authentication and authorization |
| Phase 7 | Pipeline orchestration, workflow reliability, recovery and lifecycle management |
| Phase 7.5a | Latest completed implementation and automated test validation |

See the `docs/` directory for detailed phase documentation.

## Technology Stack

- Java 21
- Spring Boot 3.3.5
- Maven
- Git and GitHub API
- Java AST Parsing
- Graph Algorithms
- JDBC
- MySQL / H2
- Docker

## Build and Test

```bash
mvn clean test
mvn clean package
```

### Latest Verified Test Results — Phase 7.5a

- Automated tests executed: 1,009
- Failures: 0
- Errors: 0
- Skipped: 1
- Build: SUCCESS

## Configuration

Configure required environment variables before running the application.

See `.env.example` for the required configuration variables. Never commit real credentials, API keys, database passwords, or webhook secrets.

## Run

```bash
mvn spring-boot:run
```

## API

Protected endpoints use HTTP Basic authentication. GitHub webhook requests use signature verification.

Example endpoints:

```text
GET  /api/analyses
GET  /api/analyses/{id}
GET  /api/analyses/{id}/test-impact
GET  /api/analyses/{id}/test-impact/summary
POST /api/webhooks/github
POST /api/analyses/{id}/test-impact/recompute
```

See `docs/phase-6-security.md` for authentication and authorization details.

## Evaluation

See `evaluation/README.md` for evaluation methodology and results.

## Project Status

**Latest completed milestone: Phase 7.5a**

Development and testing are ongoing.
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
