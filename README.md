# RepoImpact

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