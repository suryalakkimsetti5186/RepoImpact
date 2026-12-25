package com.repoimpact.config;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Static structure checks for the Phase 9 scripts, compose layers, scan policy and documents. No Docker, no network. */
class Phase9FilesTest {

    private static String read(String first, String... more) throws IOException {
        return Files.readString(Path.of(first, more));
    }

    private static final String[] SCRIPTS = {"startup-drills.ps1", "verify-hardening.ps1", "scan-image.ps1", "backup-db.ps1",
            "verify-backup-restore.ps1", "public-webhook.ps1", "check-github-token.ps1", "run-phase9-validation.ps1"};

    @Test
    void everyScriptExistsHasSynopsisAndBalancedBracesAndQuotes() throws IOException {
        for (String name : SCRIPTS) {
            String s = read("scripts", name);
            assertTrue(s.contains(".SYNOPSIS"), name + " needs a .SYNOPSIS");
            assertTrue(s.contains("$ErrorActionPreference = 'Stop'"), name + " must stop on errors");
            assertTrue(count(s, '{') == count(s, '}'), name + ": unbalanced braces");
            assertTrue(count(s, '(') == count(s, ')'), name + ": unbalanced parentheses");
        }
    }

    private static long count(String s, char c) {
        return s.chars().filter(ch -> ch == c).count();
    }

    @Test
    void everyScriptHasADryRunOrIsReadOnlyAndNoneEchoesSecrets() throws IOException {
        for (String name : SCRIPTS) {
            String s = read("scripts", name);
            boolean dry = s.contains("[switch]$DryRun");
            boolean readOnly = name.equals("verify-hardening.ps1") || name.equals("backup-db.ps1") || name.equals("verify-backup-restore.ps1");
            assertTrue(dry || readOnly, name + " needs -DryRun or must be read-only");
            assertFalse(Pattern.compile("Write-Host[^\\n]*\\$(token|secret|password)\\b(?!\\.Length)", Pattern.CASE_INSENSITIVE).matcher(s).find(),
                    name + " prints a secret variable");
            assertFalse(s.contains("docker.sock"), name + " must not use the Docker socket");
            assertFalse(s.contains("git reset") || s.contains("git clean"), name + " must not run destructive git commands");
        }
    }

    @Test
    void drillsNeverTouchTheRealProjectEnvOrVolume() throws IOException {
        String s = read("scripts", "startup-drills.ps1");
        assertTrue(s.contains("repoimpact-drill-"));
        assertTrue(s.contains("--env-file"));
        assertFalse(Pattern.compile("(?m)^[^#\\n]*\\bdown\\b[^\\n]*-v").matcher(s.replace("& docker @compose down -v", "")).find(),
                "down -v is allowed only through the drill project variable");
        assertTrue(s.contains("& docker @compose down -v --remove-orphans"));
        assertTrue(s.contains("-p', $project"), "every compose call carries the drill project name");
        assertFalse(s.contains("Get-Content .env"), "the real .env must not be read");
        String o = read("docker-compose.drill.yml");
        assertTrue(o.contains("env_file: !override"));
        assertTrue(o.contains("restart: \"no\""));
    }

    @Test
    void drillScriptToleratesDockerWritingProgressToStderrUnderWindowsPowerShell51() throws IOException {
        String s = read("scripts", "startup-drills.ps1");
        int fn = s.indexOf("function Invoke-Drill");
        assertTrue(fn > 0);
        assertTrue(s.indexOf("$ErrorActionPreference = 'Continue'", fn) > fn, "native stderr lines must not abort a drill (seen on a real run)");
        for (String name : new String[]{"verify-hardening.ps1", "backup-db.ps1", "verify-backup-restore.ps1"}) {
            assertFalse(Pattern.compile("\\(docker compose ps -q[^)]*\\)\\.Trim").matcher(read("scripts", name)).find(), name + ": a failed compose call returns nothing; cast to string before Trim()");
        }
    }

    @Test
    void scriptsAvoidTemplatesAndArgumentsThatWindowsPowerShell51Mangles() throws IOException {
        assertFalse(read("scripts", "verify-hardening.ps1").contains("index .HostConfig"), "quoted template keys are stripped by PowerShell 5.1; use {{json ...}}");
        for (String name : new String[]{"backup-db.ps1", "verify-backup-restore.ps1"}) {
            assertFalse(Pattern.compile("-p`?\"`?\\$MYSQL_ROOT_PASSWORD").matcher(read("scripts", name)).find(), name + ": pass the password through MYSQL_PWD, not on the command line");
        }
        String drill = read("scripts", "startup-drills.ps1");
        assertTrue(drill.contains("failure-analysis block"), "the drill accepts the code in Spring Boot's failure analysis output too");
    }

    @Test
    void composeHasLimitsRotationAndNoDeprecatedOrUnsafeSettings() throws IOException {
        String c = read("docker-compose.yml");
        assertTrue(c.contains("mem_limit:") && c.contains("cpus:"));
        assertTrue(c.contains("max-size:") && c.contains("max-file:") && c.contains("json-file"));
        assertFalse(c.contains("docker.sock"));
        assertFalse(c.contains("3306:3306"));
        assertFalse(c.contains("privileged"));
        String h = read("docker-compose.hardened.yml");
        assertTrue(h.contains("read_only: true") && h.contains("tmpfs:") && h.contains("cap_drop:") && h.contains("no-new-privileges"));
        assertFalse(Pattern.compile("(?m)^  mysql:").matcher(h).find(), "read-only root must not be applied to MySQL");
    }

    @Test
    void scanPolicyIsPinnedAndFailsOnHighAndCriticalWithAnEmptyExceptionList() throws IOException {
        String s = read("scripts", "scan-image.ps1");
        assertTrue(s.contains("HIGH,CRITICAL"));
        assertTrue(Pattern.compile("aquasec/trivy:\\d+\\.\\d+\\.\\d+").matcher(s).find(), "Trivy version must be pinned");
        assertTrue(s.contains("--exit-code 1") && s.contains("--format json") && s.contains("--format table"));
        assertTrue(s.contains("docker save"), "image is scanned from a tar, not through the Docker socket");
        assertTrue(s.contains("--download-java-db-only") && s.contains("--skip-java-db-update"), "the 1 GB Java DB is fetched separately with retries");
        assertTrue(s.contains("ghcr.io/aquasecurity/trivy-java-db") && s.contains("public.ecr.aws/aquasecurity/trivy-java-db"), "fallback registries for a dropped download");
        String ignore = read("ops", "trivy", ".trivyignore");
        assertTrue(ignore.lines().noneMatch(l -> l.matches("^CVE-\\d{4}-\\d+.*")), "no undocumented exception may be added silently");
        assertTrue(read("ops", "trivy", "policy.md").contains("not been run"));
    }

    @Test
    void phase9DocumentsExistAndCarryTheirStatusHonestly() throws IOException {
        for (String doc : new String[]{"phase-9-public-webhook.md", "phase-9-webhook-delivery-checklist.md", "phase-9-startup-drills.md",
                "phase-9-deployment-hardening.md", "phase-9-mysql-backup-restore.md", "phase-9-github-token-validation.md",
                "phase-9-pr-comment-verification.md", "phase-9-java-impact-analysis.md", "phase-9-completion-report.md"}) {
            assertTrue(Files.size(Path.of("docs", doc)) > 300, doc + " is missing or empty");
        }
        String report = read("docs", "phase-9-completion-report.md");
        assertTrue(report.contains("AWAITING ENVIRONMENT VALIDATION"));
        for (String area : new String[]{"Phase 8 baseline verification", "Regression tests", "Public GitHub webhook", "Java change-impact analysis",
                "Precision and recall", "Docker resource limits", "Safe logging and rotation", "MySQL backup and restore", "Read-only filesystem",
                "Image vulnerability scan", "Startup failure — wrong DB password", "Startup failure — missing admin hash",
                "Startup failure — unreachable DB", "GitHub token validation", "PR comments", "Final ZIP validation"}) {
            assertTrue(report.contains("| " + area + " |"), "report row missing: " + area);
        }
    }

    @Test
    void impactScenarioFilesAreComplete() throws IOException {
        assertTrue(Files.exists(Path.of("evaluation", "live-scenario", "ground-truth.txt")));
        assertTrue(Files.exists(Path.of("evaluation", "live-scenario", "base", "src", "main", "java", "com", "acme", "shop", "PricingService.java")));
        assertTrue(Files.exists(Path.of("evaluation", "live-scenario", "head", "src", "main", "java", "com", "acme", "shop", "PricingService.java")));
        String truth = read("evaluation", "live-scenario", "ground-truth.txt");
        assertTrue(truth.contains("CHANGED ") && truth.contains("AFFECTED ") && truth.contains("UNAFFECTED "));
    }

    @Test
    void envExampleDocumentsThePhase9Variables() throws IOException {
        String e = read(".env.example");
        for (String v : new String[]{"REPOIMPACT_APP_MEM_LIMIT", "REPOIMPACT_APP_CPUS", "REPOIMPACT_DB_MEM_LIMIT", "REPOIMPACT_DB_CPUS",
                "REPOIMPACT_LOG_MAX_SIZE", "REPOIMPACT_LOG_MAX_FILES"}) {
            assertTrue(Pattern.compile("(?m)^#?\\s*" + v + "=").matcher(e).find(), v + " missing from .env.example");
        }
    }
}
