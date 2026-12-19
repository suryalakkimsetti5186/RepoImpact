# Phase 7.4 – Automatic workflow (checkpoint 7.4a: pull request source and crash-safe acceptance)

Phase 7.4 connects webhook → analysis → test-impact → execution → PR comment. It is delivered in four checkpoints.
**7.4a (this document's scope) changes no automation.** It makes two things reliable that the later checkpoints build on:
knowing where a pull request's commits come from, and not losing a webhook that was accepted just before a crash.

| Checkpoint | Content | Status |
| --- | --- | --- |
| 7.4a | Head-repository capture, fork-aware execution decision, crash-safe acceptance and dispatch | validated on Maven (772 tests) |
| 7.4b | Interruption recovery (RUNNING analyses, test-impact runs), eligibility rules, supersede check before execution | validated on Maven (826 tests) |
| 7.4c | Pipeline coordinator, comment scheduler, `auto-run-tests` / `auto-comment` / `run-tests-on-push` flags | validated on Maven (884 tests) |
| 7.4d | Startup reconciler, end-to-end workflow tests, complete workflow documentation | validated on Maven (927 tests) |
| 7.5a | Lifecycle rules, workflow history, CANCELLED status, logical event idempotency | implemented; awaiting Maven validation |
| 7.5b | Leases, claiming, multi-instance-safe recovery | planned |
| 7.5c | Failure classification, bounded retry with backoff | planned |
| 7.5d | Metrics, operational APIs, cancellation endpoint, end-to-end tests | planned |

## Verification status

| Part | Status |
| --- | --- |
| Source parsing, storage, resolver, dispatcher, policy | Unit tested; JDBC parts on H2 in MySQL mode (not real MySQL) |
| Webhook with the real security chain | MockMvc tests |
| Real GitHub webhooks and real forks | **Unverified** (only hand-written payloads) |
| Docker isolation | **Unverified** (unchanged since 7.1/7.2; fake sandbox only) |

## Where a pull request comes from

`pull_request.head.repo` and `base.repo` are read from the **signature-checked** payload and stored in the new table
`analysis_run_source` (keyed by the GitHub delivery id; new table, so existing databases need no `ALTER`).

* Identity is decided by the numeric **repository ids**. Names are for display only (names can be renamed, transferred or reused).
* Same repository = both ids present and equal. Anything else is **not** the same repository.
* A deleted fork (`head.repo` is null), a missing or odd id, an invalid repository name, or a missing stored source all mean
  **unknown**, which every consumer treats as a fork. A fork with the same *name* as the base repository is still a fork.
* The execution runner asks `SourceHeadResolver`: same id → base repository name (execute allowed); different id →
  `fork:<name>` (never equal to the base name); unknown → nothing (recorded `HEAD_REPOSITORY_UNKNOWN`).
* **Fork policy:** `repoimpact.execution.fork-pull-requests=DENY` is the only accepted value; anything else stops the
  application at start-up. Fork pull requests are analysed and (from 7.4c) commented, **never executed**.
* The mirror fetches `refs/pull/N/head` from the **base** repository only. No URL of a fork is ever contacted. If the head
  commit is not in the mirror, the analysis fails (existing check), so the base repository is never assumed to hold it.

Consequence: when execution is enabled, a manual `POST /api/analyses/{id}/executions` on a **same-repository** pull request
now works (before 7.4a every pull request was "head unknown"). Nothing starts runs automatically yet.

## Crash-safe acceptance

The order in `WebhookService` is: **verify signature → parse → store source → accept (durable PENDING run) → hand to a worker.**

| Crash point | What happens |
| --- | --- |
| Before the source is stored, or between source and acceptance | GitHub never got an answer; the delivery shows as failed and can be redelivered. An orphan source row is harmless and is reused (first write wins). |
| After acceptance, before or while the worker takes it | The PENDING run is durable. At start-up `PendingRunDispatcher` hands every PENDING run **created before this process started** to the workers again, rebuilding the event from the stored run. Redelivery meanwhile answers `DUPLICATE`. |
| Queue full at restart | The runs that do not fit are marked `FAILED` ("queue was full after a restart"); a redelivery requeues them, as for a full queue at webhook time. |
| Run was RUNNING when the process died | 7.4b: marked INTERRUPTED at start-up; a redelivery of the webhook retries it (see below). |

A run always has its source on record (source is written first), and a missing source still fails closed.
Limitation: this assumes **one application instance per database**; with several, another instance's queued runs look like orphans.
Disable with `repoimpact.recovery.redispatch-pending=false` / `REPOIMPACT_REDISPATCH_PENDING=false`.

## Design rule for the later reconciler (7.4d)

Work is "missing" only when **no attempt was ever recorded**. Any execution row, including `NOT_EXECUTED`, `FAILED`,
`TIMED_OUT`, `BUILD_FAILED` or `INTERRUPTED`, counts as attempted or deliberately skipped and is never re-requested
automatically. A comment is re-published only when no state exists for the analysis, or the last attempt failed with
retries left.

## Configuration

| Property / variable | Default | Meaning |
| --- | --- | --- |
| `repoimpact.execution.fork-pull-requests` | `DENY` | Only `DENY` is accepted. |
| `repoimpact.recovery.redispatch-pending` / `REPOIMPACT_REDISPATCH_PENDING` | `true` | Re-dispatch orphaned PENDING analyses at start-up. |
| `repoimpact.recovery.interrupt-running` / `REPOIMPACT_INTERRUPT_RUNNING` | `true` | Mark analyses and test impact runs left RUNNING by the last process as INTERRUPTED at start-up. |

## Known limitations

* Real GitHub webhooks (including real fork payloads) have not been tested; the payload shape follows GitHub's documented format.
* Static analysis of fork code (JavaParser) still happens on the host, as it always did; it is parsing, not execution.
* One instance per database (see above).

## Milestone 7.4b: interruption recovery, eligibility, supersession

**Interrupted work.** At start-up, analysis runs and test impact runs that are `RUNNING` and were started before this
process booted are marked `INTERRUPTED` (new status value, no schema change: the status column is text). Rows started
after boot belong to this process and are never touched. Nothing is rerun by recovery. An `INTERRUPTED` analysis is
retried only when its webhook is delivered again (same path as `FAILED`: it goes back to `PENDING` and is dispatched);
an `INTERRUPTED` test impact run is recomputed on request, and its earlier results stay readable. Execution runs
were already recovered in 7.2. Disable with `repoimpact.recovery.interrupt-running=false`. Like the pending-run
re-dispatch this assumes one application instance per database. (The plan mentioned a `recover-stale-minutes` age
threshold; boot time is the exact criterion for a single instance, so no age setting exists.)

**Eligibility.** `ExecutionEligibility.decide` is a pure function; the first failing rule wins, in this order:
`EXECUTION_DISABLED`, `TEST_IMPACT_NOT_READY` and `TEST_IMPACT_STALE` (both "not ready": nothing is stored),
`HEAD_REPOSITORY_UNKNOWN`, `FORK_PR_NOT_ALLOWED`, `PUSH_EXECUTION_DISABLED` (not yet switched on: manual requests
still allow pushes until the 7.4c flag exists), `NOTHING_SELECTED`, `SUPERSEDED_BY_NEWER_ANALYSIS`, `QUEUE_FULL`.
Every decline except "not ready" is stored as a `NOT_EXECUTED` run whose reason is `CODE: text`.

**Supersession.** `AnalysisSupersession`: a newer analysis (higher id) of the same pull request for a *different* head
commit supersedes. It is checked just before the container starts (and once before the source export). A superseded
run ends `NOT_EXECUTED` / `SUPERSEDED_BY_NEWER_ANALYSIS`, releases its queue slot and starts no container. A container
that is already running is not cancelled. If the lookup fails, the run is not blocked.

**Queue full.** `TestExecutionRunner.requestAutomatic` stores a `QUEUE_FULL` decline instead of returning a bare
refusal. The manual `request` keeps its behaviour (HTTP 503, nothing stored) because a person simply retries.
`requestAutomatic` is not called by anything yet: automatic execution and comments stay off until 7.4c.

**Reconciler rule (for 7.4d).** A declined run is an attempt. `QUEUE_FULL` and `SUPERSEDED_BY_NEWER_ANALYSIS` rows,
like every other `NOT_EXECUTED` row, are never re-requested by recovery.

**Verification.** Fake sandbox, in-memory stores and H2 only; no real Docker, GitHub or MySQL run.

## Milestone 7.4c: pipeline coordinator and comment scheduler

All three switches are **off by default**. With the defaults the application behaves exactly as in 7.4b.

| Property | Environment | Default | Meaning |
| --- | --- | --- | --- |
| `repoimpact.auto-run-tests` | `REPOIMPACT_AUTO_RUN_TESTS` | `false` | After analysis and test impact finish, ask the runner to execute the selected tests. Needs `repoimpact.execution.enabled=true` and a verified Docker setup, otherwise a decline is stored. |
| `repoimpact.auto-comment` | `REPOIMPACT_AUTO_COMMENT` | `false` | Publish pull request comments for finished results. Also needs `repoimpact.github.comments.enabled=true` and a token (7.3); without them nothing is published and a warning is printed at start-up. |
| `repoimpact.run-tests-on-push` | `REPOIMPACT_RUN_TESTS_ON_PUSH` | `false` | Lets push events take part in automatic execution. It **never starts anything by itself**: with `auto-run-tests=false` nothing is requested whatever this says. |
| `repoimpact.comment-queue-capacity` | `REPOIMPACT_COMMENT_QUEUE_CAPACITY` | `50` | Pending comment publishes before new ones are rejected. |

Only `true` / `false` (any case) are accepted; any other value stops the start-up and names the property.

**Flow.** push or PR webhook → stored source and run (7.4a) → analysis → test impact (existing `afterAnalysis`) →
`PipelineCoordinator.afterImpact(analysisId)` → `TestExecutionRunner.requestAutomatic` (queues only; the webhook and
the analysis thread never wait for a test) → execution stored → finished hook → `CommentScheduler`.

**PipelineCoordinator.** It decides only whether to *ask*. Rules (eligibility, forks, push, nothing selected,
superseded, queue room) stay in `ExecutionEligibility` inside the runner, which stores every decline.
- Asks only when `auto-run-tests` is on, the analysis is COMPLETED and the test impact result is COMPLETED for the analysed head commit.
- Asks **at most once per analysis**. Any stored execution row (COMPLETED, FAILED, TIMED_OUT, BUILD_FAILED, INTERRUPTED, NOT_EXECUTED incl. `QUEUE_FULL` / `SUPERSEDED_BY_NEWER_ANALYSIS`, QUEUED, RUNNING) means "attempted", so a failed, interrupted or declined run is never rerun automatically; a re-request is a manual act. A second caller for the same analysis at the same moment is refused (`REQUEST_IN_PROGRESS`).
- Never requests optional tests; never runs the whole project.
- A request that throws stores nothing and is logged with the exception class only; a later call may ask again.
- Does not cancel a running container when a newer analysis arrives; the newer analysis simply supersedes older queued runs (7.4b).

**Push versus pull request.** A push is asked for like a PR. With `run-tests-on-push=false` the runner stores
`PUSH_EXECUTION_DISABLED` and no source is exported. Pull requests from forks or with an unknown head repository are
stored as `FORK_PR_NOT_ALLOWED` / `HEAD_REPOSITORY_UNKNOWN` and never executed. Manual `request` calls are not affected by any of the three switches.

**CommentScheduler.** Separate from execution, with its own single daemon thread and bounded queue.
- Does nothing unless `auto-comment=true` and comments are enabled (7.3).
- Triggers: test impact finished with `auto-run-tests` off (analysis-only report); a run was queued (queued report); every execution that reaches a final status, including FAILED, INTERRUPTED and stored declines. A finished manual run is reported too when `auto-comment` is on.
- Never for pushes, never for incomplete analysis or test impact.
- Requests for an analysis already waiting are coalesced. Identical text is skipped and superseded analyses are never posted by `PrCommentService` (7.3), so repeated triggers cannot duplicate or overwrite a newer report.
- A GitHub or other failure is logged (kind only, no message), recorded by the service, and never touches stored results. A full comment queue drops the request; the result stays stored and can be published manually. The 7.4d reconciler will pick up comments that never got an attempt.

**Not in 7.4c.** The startup reconciler (7.4d). A manual recompute of test impact does not trigger the pipeline.

**Verification (7.4c).** Real runner and stores with a fake sandbox, a fake comment publisher and in-memory stores; no real Docker, GitHub or MySQL. Spring wiring is only exercised by `WorkflowWiringTest` (settings bean) and the application start.

## Milestone 7.4d: startup reconciliation, complete workflow and limits

### The complete lifecycle

1. **Webhook** (HMAC verified) → stored source (head repository ids) → run accepted as PENDING → queued to the analysis workers. A crash between acceptance and dispatch is repaired at start-up by `PendingRunDispatcher` (7.4a).
2. **Analysis** (`RUNNING` → `COMPLETED` / `FAILED`) → **test impact** for the analysed commit (`RUNNING` → `COMPLETED` / `FAILED`).
3. **`PipelineCoordinator`** (only with `auto-run-tests=true`) asks the runner for the selected tests once per analysis. **`ExecutionEligibility`** decides inside the runner; every decline is stored as `NOT_EXECUTED` with a code.
4. **Execution** in the sandbox (Docker; fake in tests) → result stored → finished hook.
5. **`CommentScheduler`** (only with `auto-comment=true` and 7.3 comments enabled) → `PrCommentService` → one comment per pull request, edited in place.

### Execution attempt semantics

Any stored execution row means the execution was **attempted**, whatever its status: `COMPLETED`, `FAILED`, `TIMED_OUT`, `BUILD_FAILED`, `INTERRUPTED`, `NOT_EXECUTED` (including `QUEUE_FULL`, `SUPERSEDED_BY_NEWER_ANALYSIS`, `FORK_PR_NOT_ALLOWED`, `HEAD_REPOSITORY_UNKNOWN`, `EXECUTION_DISABLED`, `PUSH_EXECUTION_DISABLED`), `QUEUED`, `RUNNING`. Nothing automatic ever creates a second row for the same analysis. Only a person can re-request (manual `request`). There are two independent guards: the reconciler skips analyses with a row, and the coordinator refuses to ask again for one.

### Startup reconciliation (`StartupReconciler`)

Order at start-up: (1) `StaleRunRecovery` marks analyses and test-impact runs that were `RUNNING` as `INTERRUPTED` (7.4b), the runner marks queued/running executions `INTERRUPTED` (7.2); (2) `PendingRunDispatcher` re-dispatches orphaned `PENDING` analyses (7.4a); (3) the reconciler runs **once, on its own daemon thread, after the application is up**, so start-up is not held up. A failure is logged (exception class only) and never stops the application.

It fills in only steps that have **no record**:
- **Execution request**: a `COMPLETED` analysis, test impact `COMPLETED` for the analysed commit, no execution row, not superseded by a newer analysis of the same pull request, and (for pushes) `run-tests-on-push=true`. The request goes through the coordinator, so every eligibility rule, fork protection and the duplicate guard apply unchanged. A decline that results is stored like any live decline.
- **Comment**: decided from stored state only (`PrCommentService.gap`, which never calls GitHub): no comment record (`MISSING`), a stored comment that no longer matches the stored results (`OUTDATED`, for example a run finished after the last post), or a failed last attempt with fewer than `max-comment-attempts` attempts. Pull requests whose run is still `QUEUED` / `RUNNING` are skipped (the live pipeline reports them when they finish). Publishing goes through the scheduler, which coalesces repeats; `PrCommentService` itself skips identical text and never posts for a superseded analysis, so no duplicate comment is created.

Scope: analyses created within `lookback-hours` (default 24), at most `max-items` (default 20) per step, newest first, so enabling a flag on an old database never replays history. Nothing is examined for a feature whose switch is off: with every switch off a pass reads no store and sends nothing. Overlapping passes in one process return immediately (`skipped`); the pass is safe to repeat across restarts (repeating it changes nothing).

### Configuration

| Property | Environment | Default |
| --- | --- | --- |
| `repoimpact.reconcile.enabled` | `REPOIMPACT_RECONCILE_ENABLED` | `true` (harmless: does nothing while `auto-run-tests` and `auto-comment` are off) |
| `repoimpact.reconcile.lookback-hours` | `REPOIMPACT_RECONCILE_LOOKBACK_HOURS` | `24` |
| `repoimpact.reconcile.max-items` | `REPOIMPACT_RECONCILE_MAX_ITEMS` | `20` |
| `repoimpact.reconcile.max-comment-attempts` | `REPOIMPACT_RECONCILE_MAX_COMMENT_ATTEMPTS` | `3` |

Example for a trial setup (pull requests from the same repository only, push execution off):

```
REPOIMPACT_EXECUTION_ENABLED=true          # only after the Docker isolation was verified (see docs/phase-7-sandbox.md)
REPOIMPACT_AUTO_RUN_TESTS=true
REPOIMPACT_AUTO_COMMENT=true
REPOIMPACT_COMMENTS_ENABLED=true                 # see docs/phase-7-pr-comments.md for the token permissions
REPOIMPACT_RUN_TESTS_ON_PUSH=false
```

### Known limitations

- One application instance per database is assumed (pending re-dispatch, interruption by boot time, reconciler pass lock). A double start is tested not to create a second run for one analysis, but multi-instance deployment is not supported.
- A comment whose last attempt failed is retried only at a later start-up (up to the attempt limit) or by hand; there is no periodic retry.
- Execution of the last queued run is not resumed after a crash: it becomes `INTERRUPTED` and is never rerun automatically (by design).
- A pull request that changes the base branch or is closed is not treated specially.
- Reports for analyses older than the lookback are never created automatically.

### What has and has not been validated

Validated on Maven (H2, in-memory stores): all unit and workflow tests, including the 7.4d end-to-end tests with a fake sandbox and a fake GitHub comment API.
**Not validated and required before real use:** (1) **Docker** isolation (network none, non-root, resource limits, no Docker socket) on the real host, and a real test run in the runner image; (2) **GitHub**: webhook delivery with the real secret, fork and same-repository pull requests, comment create/update with the real token permissions, rate limits, GitHub Enterprise URLs; (3) **MySQL**: schema creation and all JDBC stores on the real server (tests use H2 in MySQL mode); (4) the Spring start-up order of the new beans in a running application, with the switches on.

## Milestone 7.5a: lifecycle rules, history and event idempotency

### Lifecycle rules (`store/Transitions`)

One table, written as data, decides which status changes are allowed. Both the in-memory and the JDBC stores apply it, and
a refused change throws `IllegalTransitionException` and leaves the stored run exactly as it was (no status, report or
history change). A refused change is a rule violation, not a database failure, so it is not a `StoreException`.

Analysis (`RunStatus`):

| From | May move to |
| --- | --- |
| PENDING | RUNNING, COMPLETED, FAILED, CANCELLED |
| RUNNING | COMPLETED, FAILED, INTERRUPTED |
| COMPLETED | COMPLETED (a repeated completion replaces the report, as before) |
| FAILED, INTERRUPTED | PENDING (retry by redelivery) |
| CANCELLED | nothing |

Execution (`ExecutionStatus`): QUEUED moves to RUNNING, to any result status, or to CANCELLED; RUNNING moves to a result
status or INTERRUPTED (never CANCELLED: a running container is not stopped); every finished status (NOT_EXECUTED,
COMPLETED, BUILD_FAILED, TIMED_OUT, FAILED, INTERRUPTED, CANCELLED) can only become SUPERSEDED; SUPERSEDED is final.

PENDING to COMPLETED or FAILED is allowed because the store always allowed it (the full-queue path fails a run that never
started). The rules matter most where two actors meet: a worker that finishes after an operator cancelled the run, or after
recovery marked it INTERRUPTED, can no longer complete or fail it. `ImpactJob` treats that as "someone else changed the
run": it logs one line and overwrites nothing.

Test impact runs (`TiaStatus`) keep their upsert semantics (recomputation is legal from any state), so they have no table
and no history in 7.5a.

### CANCELLED

`AnalysisStore.cancel` (PENDING only) and `TestExecutionStore.cancel` (QUEUED only) return false when the run is in any other
status: a cancellation can lose a race against a worker and that is not an error. A cancelled run is final: it is not
retried, a redelivery does not restart it, and the PR comment renderer states that the run was cancelled. **There is no HTTP
endpoint yet**; it arrives in 7.5d with authorization.

### Workflow history (`workflow_event`)

Every status change appends one row (kind, run id, analysis id, from, to, reason, time) **in the same transaction** as the
change, so history and status cannot disagree after a crash. Runs are created with `from = null`. Supersession writes one
event per superseded run. Reasons are passed through `Redactor` and cut to 1000 characters; nothing else (no logs, no test
output) is stored. Read access is `WorkflowHistory.forAnalysis` / `forRun`. Runs that existed before 7.5a have no events until
they change again. The stage of an event is its kind: ANALYSIS, EXECUTION (TEST_IMPACT is reserved).

### Logical idempotency (`analysis_event_key`)

The webhook path uses `AnalysisStore.acceptEvent`. Besides the delivery id, it recognises the **logical event**: the same
event kind, repository (case-insensitive), pull request number (or branch for a push) and head commit. The key is a SHA-256
of those fields behind a unique constraint, written in the same transaction as the run, so concurrent requests for one event
create exactly one run and the rule survives restarts. The base commit is not part of the key.

| Existing run for the event | A new delivery of the same event |
| --- | --- |
| PENDING, RUNNING, COMPLETED | DUPLICATE, nothing is analysed |
| FAILED, INTERRUPTED | retried on the same run (the 7.4b redelivery rule) |
| CANCELLED | DUPLICATE: an operator's cancellation is not undone by a redelivery |

Consequence to know about: reopening a pull request whose head commit was already analysed does not analyse it again.
Plain `AnalysisStore.accept` is unchanged (delivery id only) and writes no key. Runs created before 7.5a have no key, so a
new delivery of their event creates one new run. A duplicate delivery under a new delivery id still saves its source row
(the source is stored before acceptance, 7.4a); such rows are small and unused.

### Schema

Two new tables, `workflow_event` and `analysis_event_key`, both `CREATE TABLE IF NOT EXISTS`. No existing table is altered,
so a Phase 7.4 database upgrades by restarting. `workflow_event` has two composite unique constraints on `(analysis_id, id)`
and `(kind, run_id, id)` that act as indexes for the two history queries (`id` is already unique, so they add no rule).

### Changes to existing tests

Phase 7.5a changes how a delivery is matched, so three existing webhook tests were adapted and the reason is recorded here:
`WebhookServiceTest.pullRequestIsAcceptedAndAnalysed` sent one pull request and commit under three delivery ids and now gives
each action its own head commit; `differentDeliveriesForTheSameCommitsAreSeparateRuns` asserted the opposite of the approved
rule and became `differentDeliveriesForDifferentCommitsAreSeparateRuns` (a new test covers the same-commit case);
`WebhookServiceSourceTest`'s recording store also records `acceptEvent`. No assertion was removed from any other test.

### Not validated

JDBC behaviour was written and compiled but not executed in the development sandbox (no H2 or MySQL there); it is covered by
`JdbcLifecycleTest` and `JdbcEventTest` on H2 in MySQL mode when Maven runs, and has not been run on MySQL. Concurrent
acceptance is tested on H2, not on MySQL's InnoDB locking.
