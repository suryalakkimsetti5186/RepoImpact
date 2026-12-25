# Phase 9: pull request comment verification

PR comments stay **disabled by default** (`REPOIMPACT_COMMENTS_ENABLED=false`) and nothing here enables them for you.

## What already exists
`PrCommentService` posts or updates one marker-tagged comment per PR. Unit tests use a fake API. In Phase 7.6 the live test class `GitHubLiveIT` passed 2 of its 3 tests against the real GitHub API on a dedicated repository (create/find/edit a real PR comment; wrong token rejected as unauthorized without leaking the token); its webhook round-trip test was never run.

## Verification procedure (dedicated test repository only)
1. `scripts\check-github-token.ps1 -Repo owner/test-repo -PullRequest 1` must print PASS for token, repository and PR.
2. Run the live test: set `REPOIMPACT_IT_GITHUB_TOKEN`, `REPOIMPACT_IT_GITHUB_REPO` (and for the round trip `REPOIMPACT_IT_LIVE_INSTANCE_URL`, `REPOIMPACT_IT_LIVE_ADMIN_USER`, `REPOIMPACT_IT_LIVE_ADMIN_PASSWORD`), then `mvn -Pintegration clean verify -Dit=GitHubLiveIT > live.log 2>&1`.
3. Open the PR in the browser and confirm independently: exactly one RepoImpact comment, content matches the analysis.
4. Duplicate handling: re-run or redeliver the webhook; the comment is edited, not duplicated (`GitHubLiveIT` asserts one comment).
5. Insufficient permission: use a token without write access; the API must answer 403/404 and RepoImpact must record a classified, non-retried permission failure without leaking the token.
Status: **AWAITING ENVIRONMENT VALIDATION**; no success is claimed from mocks.
