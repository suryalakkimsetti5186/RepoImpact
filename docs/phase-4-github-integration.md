# Phase 4: GitHub integration

A push or a pull-request event now produces a stored impact report with no manual step.

```
GitHub ──webhook──> POST /api/webhooks/github
   1. verify X-Hub-Signature-256 (HMAC-SHA256 over the raw body)      WebhookSignature
   2. filter: push, pull_request (opened | synchronize | reopened)     WebhookPayloadParser
   3. register the delivery once (unique delivery id) -> run PENDING   AnalysisStore.accept
   4. answer 202 immediately; analysis continues on a worker           WebhookService
   5. clone/fetch a bare mirror, pick base and head                    RepositoryManager
   6. diff -> changed methods -> graph -> affected methods             ImpactJob -> CommitImpactService (Phases 1-3)
   7. save changed + affected methods (CONFIRMED/INFERRED/UNKNOWN kept) JdbcAnalysisStore (MySQL)
```

## Configuration (environment variables)

| Variable | Meaning |
|---|---|
| `GITHUB_WEBHOOK_SECRET` | Required. Without it every delivery is refused with 503. |
| `GITHUB_TOKEN` | Optional, for private repositories (read-only contents access). Sent through git's environment, never on a command line. |
| `REPOIMPACT_DB_URL`, `REPOIMPACT_DB_USER`, `REPOIMPACT_DB_PASSWORD` | MySQL connection. Tables are created from `schema.sql` at start-up. |
| `REPOIMPACT_ALLOWED_REPOS` | Optional comma list of `owner/name`; empty = any repository that sends a correctly signed event. |
| `REPOIMPACT_WORKSPACE` | Where mirrors are kept (default `./workspace`). |

GitHub side: webhook URL `https://<host>/api/webhooks/github`, content type `application/json`, the same secret, events "Pushes" and "Pull requests".

## Decisions

* **Base and head.** A push compares `before..after`. A pull request compares from the *merge base* of the event's base and head commits (what GitHub's "Files changed" shows), so changes that landed on the base branch after the PR was opened are not blamed on it; both the event's base and the commit actually used are stored (`base_sha`, `compare_base_sha`). A new branch is compared from where it left the default branch, else from its parent, else from the empty tree.
* **No working-tree checkout.** The mirror is bare; base and head are exported with `git archive` (existing Phase 3 code), so a later push cannot change what is being analysed and no repository code is ever executed.
* **Fork pull requests** are fetched from `refs/pull/N/head` of the base repository.
* **Clone urls are never taken from the payload.** They are built from the validated `owner/name`; names such as `..` or `a/b/c` are rejected.
* **Duplicates.** `analysis_run.delivery_id` is unique. A second delivery of the same id (GitHub redelivery, retry, simultaneous requests) returns the existing run and queues nothing. If that run FAILED, the redelivery re-queues the same run, so a temporary outage can be recovered from GitHub's "Redeliver" button. Different deliveries for the same commits are separate runs.
* **Failures are recorded, not lost**: a missing commit, an unreachable remote or an analyser error leaves a FAILED run with the reason. A full queue answers 503 so GitHub can redeliver.
* **Confidence is not changed**: the report stores what `CommitImpactService` returned.

## Reading reports

`GET /api/analyses?repository=owner/name&limit=20` and `GET /api/analyses/{id}`.
These endpoints have **no authentication yet**; do not expose them publicly until Phase 5-style access control exists.

## Not covered

No PR comment or status check is posted back to GitHub; no GitHub App authentication (a token is used instead); only Java files produce methods; mirrors are never garbage-collected.
