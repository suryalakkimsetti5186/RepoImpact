package com.repoimpact.config;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Static checks on the Phase 8 packaging files. They do not run Docker; see docs/phase-8-deployment.md for that. */
class DeploymentFilesTest {

    private static String read(String file) throws IOException {
        return Files.readString(Path.of(file));
    }

    @Test
    void everyEnvironmentVariableOfApplicationPropertiesIsDocumentedInEnvExample() throws IOException {
        Matcher m = Pattern.compile("\\$\\{([A-Z][A-Z0-9_]+)[:}]").matcher(read("src/main/resources/application.properties"));
        Set<String> used = new HashSet<>();
        while (m.find()) {
            used.add(m.group(1));
        }
        String example = read(".env.example");
        for (String name : used) {
            assertTrue(Pattern.compile("(?m)^#?\\s*" + name + "=").matcher(example).find(), name + " missing from .env.example");
        }
        assertTrue(used.size() > 40, "the scan found only " + used.size());
    }

    @Test
    void envExampleHoldsNoRealLookingSecrets() throws IOException {
        String example = read(".env.example");
        assertFalse(example.contains("github_pat_"));
        assertFalse(example.contains("ghp_"));
        assertFalse(Pattern.compile("\\$2[aby]\\$\\d{2}\\$[./A-Za-z0-9]{53}").matcher(example).find(), "a real BCrypt hash");
        assertTrue(example.contains("REQUIRED") && example.contains("OPTIONAL"));
        assertTrue(Pattern.compile("(?m)^REPOIMPACT_ADMIN_PASSWORD_HASH='\\$").matcher(example).find(), "hash must be single-quoted");
    }

    @Test
    void dockerfileIsMultiStageNonRootWithHealthcheckAndGit() throws IOException {
        String d = read("Dockerfile");
        assertTrue(Pattern.compile("(?m)^FROM .* AS build").matcher(d).find());
        assertTrue(d.contains("eclipse-temurin:21-jre"));
        assertTrue(d.contains("EXPOSE 8080"));
        assertTrue(d.contains("HEALTHCHECK"));
        assertTrue(d.contains("/api/health"));
        assertTrue(d.contains("install -y --no-install-recommends git"));
        int user = d.lastIndexOf("USER repoimpact");
        assertTrue(user > 0 && user < d.indexOf("ENTRYPOINT"), "must switch to a non-root user before ENTRYPOINT");
        assertFalse(d.contains("USER root"));
    }

    @Test
    void composeHasHealthGatedDatabaseNamedVolumesAndNoSocketOrDatabasePort() throws IOException {
        String c = read("docker-compose.yml");
        assertTrue(c.contains("image: mysql:8.4"));
        assertTrue(c.contains("healthcheck:"));
        assertTrue(c.contains("condition: service_healthy"));
        assertTrue(c.contains("mysql-data:/var/lib/mysql"));
        assertTrue(c.contains("restart: unless-stopped"));
        assertTrue(c.contains("workspace:/workspace"));
        assertTrue(c.contains("REPOIMPACT_EXECUTION_ENABLED: \"false\""));
        assertFalse(c.contains("docker.sock"), "the Docker socket must never be mounted");
        assertFalse(c.contains("3306:3306"), "MySQL must not be published");
        assertFalse(Pattern.compile("(?i)github_pat_|ghp_").matcher(c).find());
    }

    @Test
    void ignoreFilesKeepSecretsAndLogsOutOfGitAndTheImage() throws IOException {
        String g = read(".gitignore");
        for (String entry : new String[]{".env", "*.log", "workspace/", "target/"}) {
            assertTrue(g.lines().anyMatch(entry::equals), entry + " missing from .gitignore");
        }
        String d = read(".dockerignore");
        for (String entry : new String[]{".env", "target/", ".git/", "workspace/"}) {
            assertTrue(d.lines().anyMatch(entry::equals), entry + " missing from .dockerignore");
        }
    }
}
