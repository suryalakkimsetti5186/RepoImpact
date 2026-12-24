# Phase 7.1 – Execution sandbox (design and status)

Milestone 7.1 delivers the building blocks for running the Phase 5-selected tests in isolation.
**Nothing in 7.1 is wired in yet**: no webhook, endpoint, scheduler or setting starts a container, so
execution is effectively disabled. Wiring (7.4) will keep it disabled by default.

## Verification status (read this first)

| Claim | Status |
|---|---|
| Docker command contains every hardening flag, no mounts, no socket | Unit-tested (command strings only) |
| Process control: timeout, kill, `rm -f`, log/result caps, interrupt | Unit-tested **with a fake process** |
| Surefire result parsing, XXE/zip-bomb limits, reconciliation, verdicts | Unit-tested |
| `run-tests.sh` unpack → Maven → zip protocol | Run once against a *fake `mvn`* outside a container |
| Real container isolation (read-only root, no network, caps dropped, limits) | **NOT verified – needs Docker** |
| Runner image builds and runs Maven | **NOT verified** |
| Offline dependency cache works for a real project | **NOT verified** |
| GitHub integration | Not started (7.3) |

## Threat model

A PR's tests are arbitrary code written by the PR author. They run in a fresh container per run. The
RepoImpact application never runs them itself and never gives them access to its Docker socket, secrets
or tokens (the source tree is a plain export: no `.git`, no symlinks, no credentials).

## Isolation applied by `DockerCommandBuilder`

`docker run -i --init --pull never`, user `10001:10001`, `--read-only`, `--cap-drop ALL`,
`--security-opt no-new-privileges`, `--pids-limit`, `--memory` (= `--memory-swap`), `--cpus`,
`--ulimit nofile/core`, tmpfs for `/tmp`, `/work`, `/home/runner`, labels `repoimpact=1`.
No `--privileged`, no host bind mounts, no docker socket, no bare `-e NAME` (so host environment variables
cannot leak in). Optional `--runtime` (e.g. `runsc` for gVisor).

### Network modes
* **OFFLINE_CACHE** – `--network none`; a read-only named volume mounted at `/m2-cache`; Maven runs with
  `-o` and `-Dmaven.repo.local.tail=/m2-cache`. If a dependency is missing the build fails with
  `BUILD_FAILED / DEPENDENCIES_UNAVAILABLE` – it never reaches out.
* **INTERNAL_MIRROR** – container joins a dedicated `--internal` Docker network whose only peer is a Maven
  caching proxy. `host`, `bridge` and `none` are refused as the network name.

## Data path (deviation from the approved plan)

The plan used `docker cp`. That cannot write into a read-only root filesystem and cannot read a tmpfs after
exit, so instead: the source tree goes in as a **zip on stdin**; a **zip comes out on stdout** (`exit-code`
plus `reports/*.xml`); Maven's build log goes to **stderr**. Output is bounded (head for results, tail for
the log). Results are treated as untrusted: DTDs disabled, entry count/size/total limits, flat names only.

## Run statuses
`NOT_EXECUTED`, `QUEUED`, `RUNNING`, `COMPLETED`, `BUILD_FAILED`, `TIMED_OUT`, `FAILED`, `INTERRUPTED`,
`SUPERSEDED`. `COMPLETED` means test reports were produced and read – failing tests still give COMPLETED.
A build that exits 0 but produced no reports is `FAILED / NO_TESTS_EXECUTED`, never success. Selected tests
with no report are `NOT_RUN`, never "passed".

## Maven dependencies: offline cache vs internal mirror

You have no private mirror. The offline cache is implemented on the consuming side and fails closed, but its
**reliability depends on the cache being complete**, which cannot be proven without running it:

1. Surefire downloads its test provider only when tests are forked, so `dependency:go-offline` is not enough.
   `docker/runner/warm-cache.sh` therefore runs a full `mvn test` of a **trusted** checkout once, with
   network, into the volume.
2. Anything the PR adds (a new dependency, a new plugin) is missing from the cache → the run reports
   `DEPENDENCIES_UNAVAILABLE` rather than fetching it. That is the safe behaviour, but it will happen.
3. Re-warm the cache when the default branch's dependencies change.

If that proves too brittle, the safest alternative is a caching mirror (e.g. Nexus or Artifactory OSS) on a
Docker network created with `--internal`; the mirror container is also attached to a normal network so it can
reach Maven Central, while test containers can reach only the mirror:

```yaml
services:
  nexus:
    image: sonatype/nexus3:<pinned-version>
    networks: [mirror-internal, egress]
networks:
  mirror-internal: { internal: true }
  egress: {}
```
Then set `INTERNAL_MIRROR` with that network and the mirror's URL (a Maven Central proxy repository group).

## Host requirements (for later milestones)
Use a dedicated executor host or rootless Docker. Docker Desktop is for local development only. The
application's own Docker socket must never be mounted into the sandbox (it is not, by construction).

## Manual verification you must do before trusting this (needs Docker)
```
docker build -t repoimpact/runner:1.0.0 docker/runner
docker run --rm --network none --read-only --cap-drop ALL repoimpact/runner:1.0.0 id          # uid 10001
docker run --rm --network none repoimpact/runner:1.0.0 sh -c "wget -T3 -qO- http://example.com || echo blocked"
docker/runner/warm-cache.sh <volume> <path-to-trusted-checkout>
```
An opt-in Docker integration test (`REPOIMPACT_DOCKER_TESTS=1`) is planned for 7.4; it does not exist yet.
