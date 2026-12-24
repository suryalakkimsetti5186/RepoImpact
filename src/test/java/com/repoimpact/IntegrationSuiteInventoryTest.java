package com.repoimpact;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards the split between the default build and the integration profile: the regression run (mvn clean test) must not
 * depend on Docker, Testcontainers or MySQL, and every integration test must really contain tests.
 */
class IntegrationSuiteInventoryTest {

    private static final Path TESTS = Path.of("src", "test", "java");

    private static List<Path> javaFiles() throws IOException {
        try (Stream<Path> walk = Files.walk(TESTS)) {
            return walk.filter(p -> p.toString().endsWith(".java")).toList();
        }
    }

    @Test
    void noRegressionTestTouchesTestcontainersOrARealMySql() throws IOException {
        for (Path p : javaFiles()) {
            String name = p.getFileName().toString();
            if (name.endsWith("Test.java") && !name.equals("IntegrationSuiteInventoryTest.java")) {
                String text = Files.readString(p);
                assertFalse(text.contains("org.testcontainers"), name + " must not use Testcontainers");
                assertFalse(text.contains("MySqlSupport"), name + " must not need a real MySQL");
                assertFalse(text.contains("DockerSupport"), name + " must not need Docker");
            }
        }
    }

    @Test
    void everyIntegrationTestClassContainsTests() throws IOException {
        int count = 0;
        for (Path p : javaFiles()) {
            String name = p.getFileName().toString();
            if (name.endsWith("IT.java")) {
                count++;
                assertTrue(Files.readString(p).contains("@Test"), name + " has no @Test methods");
            }
        }
        assertTrue(count >= 25, "expected the full integration suite, found " + count + " IT classes");
    }

    @Test
    void theIntegrationProfileAndItsPlumbingAreConfigured() throws IOException {
        String pom = Files.readString(Path.of("pom.xml"));
        assertTrue(pom.contains("<id>integration</id>"));
        assertTrue(pom.contains("maven-failsafe-plugin"));
        assertTrue(pom.contains("org.testcontainers"));
        assertTrue(pom.matches("(?s).*<artifactId>testcontainers</artifactId>\\s*<version>[^<]+</version>\\s*<scope>test</scope>.*"),
                "Testcontainers must be test scope only");
        assertEquals(1, pom.split("<artifactId>testcontainers</artifactId>", -1).length - 1);
    }

    @Test
    void everyRequiredAreaHasIntegrationCoverage() {
        for (String area : List.of("store/MySqlLeaseIT", "store/MySqlConcurrencyIT", "store/MySqlTimeSemanticsIT", "store/MySqlSchemaMigrationIT",
                "store/MultiInstanceIT", "store/MultiProcessIT", "cluster/TwoInstanceApplicationIT", "cluster/CrashRecoveryIT",
                "exec/DockerSandboxIT", "github/GitHubWebhookReplayIT", "github/GitHubCommentIT", "github/GitHubLiveIT")) {
            assertTrue(Files.isRegularFile(TESTS.resolve("com/repoimpact/" + area + ".java")), "missing " + area);
        }
        for (String fixture : List.of("ok", "failing", "slow", "isolation", "properties")) {
            assertTrue(Files.isRegularFile(Path.of("src", "test", "resources", "fixtures", "docker", fixture, "pom.xml")), fixture);
        }
    }
}
