# Phase 7.3 – Pull request comments

Phase 7.3 adds the pieces that write RepoImpact's result into a pull request as **one comment per pull request**:
a GitHub client, a comment renderer, a publishing service and two REST endpoints. **Nothing posts a comment
automatically in this milestone.** Posting is triggered only by an ADMIN calling the endpoint; automatic posting is
milestone 7.4. Comments are **disabled by default**.

## Verification status

| Part | Status |
| --- | --- |
| GitHub client (paging, headers, rate limits, retries, timeouts, error mapping) | Tested against a **local fake HTTP server**. **Not tested against github.com or GitHub Enterprise.** |
| Renderer (escaping, caps, truncation, golden text) | Unit tested. |
| Service (duplicates, state loss, stale analyses, failures, time budget) | Unit tested with a fake GitHub API. |
| State store | In-memory and JDBC (H2 in MySQL mode) contract tests. **Not run against real MySQL.** |
| REST endpoints and security | MockMvc tests with the real Phase 6 security chain. |
| Real GitHub integration | **Unverified.** Follow "Manual validation" below with a throw-away repository. |
| Docker isolation (Phase 7.1/7.2) | Unchanged and still **unverified** against a real Docker daemon. |

## Configuration

| Property / environment variable | Default | Meaning |
| --- | --- | --- |
| `repoimpact.github.comments.enabled` / `REPOIMPACT_COMMENTS_ENABLED` | `false` | Master switch. While `false` no GitHub client is built and no call is ever made. |
| `repoimpact.github.api-base-url` / `REPOIMPACT_GITHUB_API_URL` | `https://api.github.com` | The **API** address. GitHub Enterprise Server: `https://HOST/api/v3`. Must be `https` (plain `http` only for `localhost`/`127.0.0.1`/`[::1]`), without user info, query or fragment. Do not confuse it with `repoimpact.github.base-url`, which is the git host used for cloning. |
| `repoimpact.github.comments.token` / `GITHUB_COMMENT_TOKEN` | empty | Token used for comments. If empty, `GITHUB_TOKEN` is used. When comments are enabled and neither is set, the application refuses to start. |
| `repoimpact.github.comments.connect-timeout-seconds` | `5` | Connection timeout (1–30). |
| `repoimpact.github.comments.request-timeout-seconds` | `10` | Timeout of one request (1–60). |
| `repoimpact.github.comments.max-attempts` | `3` | Attempts per call for temporary failures (1–5). |
| `repoimpact.github.comments.max-rate-limit-wait-seconds` | `5` | Longest rate-limit wait the server will sit out (0–30). Longer limits fail at once with the retry time. |
| `repoimpact.github.comments.total-budget-seconds` | `20` | Total time of one publish call, including lock wait, retries and waits (5–60). |

## Token permissions

The token needs to **list, create and edit comments on pull requests** of the repositories you comment on:

* Fine-grained personal access token or GitHub App: repository permission **Pull requests: Read and write**
  (or **Issues: Read and write**; pull request comments are issue comments), plus **Metadata: Read**.
* Classic token: scope `repo` (private repositories) or `public_repo` (public repositories only).
* Use a token of a dedicated bot account limited to the repositories you need. Do not reuse the token that clones
  repositories unless it already has these rights.

The token is sent **only** as an `Authorization: Bearer` header to the configured API host. Redirects are never
followed, so the token cannot be forwarded to another host. It is never written to logs, error messages, database rows
or comments; all stored and returned error text passes through the redactor, which also masks the exact token value.

## Endpoints

| Request | Who | Result |
| --- | --- | --- |
| `GET /api/analyses/{id}/pr-comment` | ADMIN, or USER with a grant for the repository | `200` with status (`POSTED`, `UPDATED`, `UNCHANGED`, `FAILED`), comment link, attempts and the last (redacted) error. `404` if nothing was posted or attempted. |
| `POST /api/analyses/{id}/pr-comment` | ADMIN only, CSRF token required | `200` `outcome` = `POSTED`, `UPDATED`, `UNCHANGED`, or `NOT_POSTED` with `reason` `COMMENTS_DISABLED`, `NOT_A_PULL_REQUEST` or `SUPERSEDED_BY_NEWER_ANALYSIS` (no GitHub call). `404` unknown analysis. `409` analysis not complete. `502` GitHub refused (401/403/404, rejected input, too many comments, bad answer). `503` with `Retry-After` for rate limits, temporary GitHub problems or missing configuration. |

Publishing is synchronous and limited to the total time budget.

## What the comment contains

The first line is the hidden marker `<!-- repoimpact:pr-report -->`. Then: a headline, the short commit id, the Phase 4
impact counts, the Phase 5 selection counts, the execution status with counts (passed, failed, errors, skipped, not run),
up to 20 failed tests with a one-line message (no stack traces), a notice that only the selected tests were run, and a
collapsible `<details>` block with the top 10 changed and top 10 impacted methods. If tests were not executed, the
comment says so and why (for example execution disabled, or a pull request that may come from a fork). Build logs,
internal error text and secrets are never included. The text is deterministic (no timestamps), so an identical report
is detected and not sent again.

Everything a pull request author can influence (method, class, file and test names, failure messages) is shown inside
inline code spans after control characters, line breaks, bidirectional controls and backticks are removed, and long
values are shortened. Inside a code span Markdown, HTML, links, images and `@mentions` do nothing, and a copy of the
marker in such text cannot be mistaken for the real one. The final text also passes through the redactor.
Comments are capped at about 60,000 characters (GitHub's limit is 65,536).

## Duplicate prevention

* The id of the comment is stored per (repository, pull request) in table `pr_comment_state`, which is unique on that pair,
  and the comment is **edited**, not re-created.
* Updates of one pull request are serialised inside the application. Concurrent requests create exactly one comment.
* If the table is lost, the comment is found again by the marker: only comments whose body **starts with** the marker count.
  An identical comment is adopted without a write; otherwise the oldest marked comment is edited. A marked comment that GitHub
  refuses to let the token edit (403/404, for example one written by someone else that starts like ours) is skipped, and a new
  comment is created.
* A comment that was deleted on GitHub is re-created when the report next changes (or the stored comment cannot be edited).

## Newer analysis wins

If a newer analysis of the same pull request exists, an older analysis neither creates nor edits the comment
(`SUPERSEDED_BY_NEWER_ANALYSIS`). This is checked before rendering, again before each write, and a last time by the state
store, which refuses to replace the state of a newer analysis with an older one. Consequence: while a newer analysis is still
pending or has failed, no comment is written for the older one.

## Failures

A failed attempt is stored as `FAILED` with a redacted message and the attempt count; the previous comment stays untouched
and the next call tries again (even with an identical report). Rate limits shorter than the configured wait are waited out
inside the time budget; longer ones fail at once and report the retry time as `Retry-After`. Server errors and network
problems are retried with a short back-off. 401/403/404 and rejected input are never retried.

## After-run hook

`TestExecutionRunner.onFinished(Consumer)` calls a hook once when a run reaches a final status (including `NOT_EXECUTED`).
**Nothing is registered in 7.3.** Milestone 7.4 will connect it to the service. A failing hook never changes the run.

## Known limitations

* Not tested against real GitHub or GitHub Enterprise. Their exact rate-limit and error behaviour may differ from the fake.
* Marker adoption cannot tell **who** wrote a marked comment. If the token may edit other people's comments and someone
  forges a marked comment before the state exists, RepoImpact may take over that comment (it then contains only RepoImpact
  text). Using a dedicated bot account makes this visible.
* The per-pull-request lock is per application instance. With several instances a rare race can still create a second comment
  while no state exists yet; the unique state row and the next publish then converge on one comment.
* The "newer analysis" check looks at the 500 most recent analyses of the repository.
* The comment is only as good as the analysis: static analysis cannot prove that unselected tests are unaffected.
* Fork pull requests are still reported as "not executed" until milestone 7.4 reads the head repository from the webhook.

## Manual validation (not yet done)

1. Create a throw-away repository and a pull request; create a fine-grained token limited to it with the permissions above.
2. Set `REPOIMPACT_COMMENTS_ENABLED=true` and `GITHUB_COMMENT_TOKEN`, start RepoImpact, let an analysis of the pull request finish.
3. `POST /api/analyses/{id}/pr-comment` as ADMIN with a CSRF token: expect `POSTED` and one comment. Repeat: expect `UNCHANGED`.
4. Delete the `pr_comment_state` row and post again: expect the same comment to be adopted, not a second one.
5. For GitHub Enterprise, set `REPOIMPACT_GITHUB_API_URL=https://HOST/api/v3` and repeat.
