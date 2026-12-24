# RepoImpact

**Automated Code Change Impact Analysis and Test Selection Platform for Java Repositories**

RepoImpact analyzes Java code changes to identify potentially affected methods, dependencies, and tests before changes are merged. It integrates with GitHub workflows to automate impact analysis, test selection, execution, and reporting.

## Key Features

- Java source-code parsing and method-level dependency analysis.
- Git commit and Pull Request change detection.
- Dependency graph construction and impact propagation.
- Test impact analysis and relevant test selection.
- GitHub webhook integration and automated reporting.
- Authentication and role-based authorization.
- Pipeline orchestration and workflow lifecycle management.
- Webhook idempotency and execution recovery.
- JDBC persistence and database schema upgrades.
- Configurable sandboxed test execution.
- Automated Pull Request comments.
- Lease-based execution coordination and retry handling.
- Integration testing with MySQL, Docker, multiple application instances, and separate processes.
- Crash recovery and operational monitoring APIs.

## Project Progress

| Phase | Implementation |
|---|---|
| 1–3.6 | Java parsing, dependency graph, impact analysis, and accuracy evaluation |
| 4 | GitHub webhooks, diff analysis, and stored reports |
| 5 | Test impact analysis and test selection |
| 6 | Authentication and role-based authorization |
| 7 | Pipeline orchestration, sandboxed execution, workflow lifecycle, recovery, and reliability |
| 7.5 | JDBC leases, fencing, retries, workflow reliability, metrics, and operational APIs |
| 7.6 | Integration testing for MySQL, Docker, multiple instances and processes, crash recovery, and GitHub integration |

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

Run the standard test suite:

```bash
mvn clean test
```

Build the application:

```bash
mvn clean package
```

Run the integration test profile:

```bash
mvn -Pintegration clean verify
```

The integration profile covers real MySQL, Docker-based sandbox execution, multiple application instances and processes, recovery scenarios, and GitHub integration tests.

**Integration requirements:**
- Docker Desktop, or an externally configured MySQL database using `REPOIMPACT_IT_MYSQL_URL` where supported.
- Docker is still required for sandbox integration tests.
- Live GitHub tests require a test repository and GitHub token.
- With `-Dit.strict=false`, unavailable infrastructure can cause tests to be skipped with a reported reason. Skipped tests must not be counted as passed.

See `docs/phase-7.6-integration.md` for configuration and validation details.

## Configuration

Configure the required environment variables before running the application.

```bash
export REPOIMPACT_DB_PASSWORD=...
export GITHUB_WEBHOOK_SECRET=...
export REPOIMPACT_ADMIN_USERNAME=admin
export REPOIMPACT_ADMIN_PASSWORD_HASH='$2a$10$...'
```

The administrator password hash must be BCrypt-encoded.

See `.env.example` and `docs/phase-6-security.md` for configuration details.

Never commit real credentials, database passwords, API keys, or webhook secrets.

## Run

```bash
mvn spring-boot:run
```

## API

Protected endpoints use HTTP Basic authentication. GitHub webhook requests use signature verification.

Example endpoints:

```http
GET  /api/analyses
GET  /api/analyses/{id}
GET  /api/analyses/{id}/test-impact
GET  /api/analyses/{id}/test-impact/summary

POST /api/webhooks/github
POST /api/analyses/{id}/test-impact/recompute
```

The recompute endpoint requires ADMIN authorization and the appropriate CSRF header.

**Roles:**
- `ADMIN` – Full access.
- `USER` – Read access to repositories granted to that account.

Without configured accounts, protected endpoints return `401 Unauthorized`.

See `docs/phase-6-security.md` for authentication and authorization details.

## Evaluation

See `evaluation/README.md` for the evaluation methodology, datasets, and results.

## Project Status

Latest implementation milestone: **Phase 7.6**

Development and validation are ongoing. Refer to the Phase 7.6 integration documentation and actual Maven test reports for the latest verified results.
