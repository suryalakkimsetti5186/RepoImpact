# Image vulnerability policy

* Tool: Trivy 0.58.1 (pinned), scanner `vuln`, run by `scripts/scan-image.ps1` on the image exported with `docker save`.
* Scope: operating-system packages of `eclipse-temurin:21-jre` and the Maven dependencies packaged in the jar.
* Threshold: the step FAILS on any fixable finding of severity HIGH or CRITICAL (`--ignore-unfixed` excludes findings that have no
  fix available yet; those are still listed in the JSON report).
* Exceptions: only entries in `ops/trivy/.trivyignore`, each with a reason and a review date. The file is currently empty.
* Reports: `scan-results/trivy-report.json` (machine readable), `scan-results/trivy-report.txt` (human readable).
* Not claimed: a passing scan means "no fixable HIGH/CRITICAL finding known to the Trivy database on the scan date". It does not
  mean vulnerability-free. The scan has not been run yet in this repository's history.
