package com.repoimpact.workflow;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Defaults, parsing and the shipped configuration files of the three switches. */
class WorkflowSettingsTest {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{([A-Z0-9_]+):([^}]*)}");

    /** Resolves "${ENV:default}" the way Spring does for a property whose value is such a placeholder. */
    private static String resolve(String raw, Map<String, String> env) {
        Matcher m = PLACEHOLDER.matcher(raw);
        assertTrue(m.matches(), raw);
        return env.getOrDefault(m.group(1), m.group(2));
    }

    private static Properties shipped() throws IOException {
        Properties p = new Properties();
        try (var in = Files.newBufferedReader(Path.of("src/main/resources/application.properties"))) {
            p.load(in);
        }
        return p;
    }

    @Test
    void everySwitchIsOffByDefault() {
        assertFalse(WorkflowSettings.OFF.autoRunTests());
        assertFalse(WorkflowSettings.OFF.autoComment());
        assertFalse(WorkflowSettings.OFF.runTestsOnPush());
        assertEquals(WorkflowSettings.OFF, WorkflowSettings.parse(null, null, null));
        assertEquals(WorkflowSettings.OFF, WorkflowSettings.parse("", "  ", ""));
    }

    @Test
    void theSwitchesAreIndependent() {
        WorkflowSettings s = WorkflowSettings.parse("true", "false", "false");
        assertTrue(s.autoRunTests());
        assertFalse(s.autoComment());
        assertFalse(s.runTestsOnPush());
        s = WorkflowSettings.parse("false", "true", "false");
        assertTrue(s.autoComment());
        assertFalse(s.autoRunTests());
        s = WorkflowSettings.parse("false", "false", "true");
        assertTrue(s.runTestsOnPush());
        assertFalse(s.autoRunTests(), "run-tests-on-push never turns automatic execution on");
    }

    @Test
    void valuesAreCaseAndSpaceInsensitive() {
        WorkflowSettings s = WorkflowSettings.parse(" TRUE ", "True", "false");
        assertTrue(s.autoRunTests());
        assertTrue(s.autoComment());
    }

    @Test
    void aMisspelledValueStopsStartUpAndNamesTheProperty() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> WorkflowSettings.parse("yes", "", ""));
        assertTrue(e.getMessage().contains("repoimpact.auto-run-tests"));
        assertThrows(IllegalArgumentException.class, () -> WorkflowSettings.parse("", "1", ""));
        assertThrows(IllegalArgumentException.class, () -> WorkflowSettings.parse("", "", "on"));
    }

    @Test
    void theShippedApplicationPropertiesDefaultToOffAndAcceptEnvironmentOverrides() throws IOException {
        Properties p = shipped();
        String[][] switches = {
                {"repoimpact.auto-run-tests", "REPOIMPACT_AUTO_RUN_TESTS"},
                {"repoimpact.auto-comment", "REPOIMPACT_AUTO_COMMENT"},
                {"repoimpact.run-tests-on-push", "REPOIMPACT_RUN_TESTS_ON_PUSH"}};
        for (String[] s : switches) {
            String raw = p.getProperty(s[0]);
            assertEquals("${" + s[1] + ":false}", raw, s[0]);
            assertEquals("false", resolve(raw, Map.of()), s[0] + " defaults to false");
            assertEquals("true", resolve(raw, Map.of(s[1], "true")), s[0] + " can be overridden from the environment");
        }
        WorkflowSettings fromFile = WorkflowSettings.parse(resolve(p.getProperty("repoimpact.auto-run-tests"), Map.of()),
                resolve(p.getProperty("repoimpact.auto-comment"), Map.of()),
                resolve(p.getProperty("repoimpact.run-tests-on-push"), Map.of()));
        assertEquals(WorkflowSettings.OFF, fromFile);
    }

    @Test
    void theExampleEnvironmentFileListsTheSwitchesAsFalse() throws IOException {
        String env = Files.readString(Path.of(".env.example"));
        assertTrue(env.contains("REPOIMPACT_AUTO_RUN_TESTS=false"));
        assertTrue(env.contains("REPOIMPACT_AUTO_COMMENT=false"));
        assertTrue(env.contains("REPOIMPACT_RUN_TESTS_ON_PUSH=false"));
    }

    @Test
    void reconciliationPropertiesAreShippedWithSafeDefaultsAndOverrides() throws IOException {
        Properties p = shipped();
        assertEquals("true", resolve(p.getProperty("repoimpact.reconcile.enabled"), Map.of()), "harmless while every switch is off");
        assertEquals("24", resolve(p.getProperty("repoimpact.reconcile.lookback-hours"), Map.of()));
        assertEquals("20", resolve(p.getProperty("repoimpact.reconcile.max-items"), Map.of()));
        assertEquals("3", resolve(p.getProperty("repoimpact.reconcile.max-comment-attempts"), Map.of()));
        assertEquals("false", resolve(p.getProperty("repoimpact.reconcile.enabled"), Map.of("REPOIMPACT_RECONCILE_ENABLED", "false")));
        String env = Files.readString(Path.of(".env.example"));
        assertTrue(env.contains("REPOIMPACT_RECONCILE_ENABLED=true"));
        assertTrue(env.contains("REPOIMPACT_RECONCILE_LOOKBACK_HOURS=24"));
    }

    @Test
    void existingSafetyDefaultsAreStillOff() throws IOException {
        Properties p = shipped();
        assertEquals("false", resolve(p.getProperty("repoimpact.execution.enabled"), Map.of()));
        assertEquals("false", resolve(p.getProperty("repoimpact.github.comments.enabled"), Map.of()));
        assertEquals("DENY", p.getProperty("repoimpact.execution.fork-pull-requests"));
    }
}
