package com.repoimpact.web;

import com.repoimpact.workflow.WorkflowSettings;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The settings bean, called directly (the Spring container itself is exercised by the application start). */
class WorkflowWiringTest {

    private final WorkflowWiring wiring = new WorkflowWiring();

    @Test
    void unsetPropertiesGiveAnInstallationWithEverythingOff() {
        assertEquals(WorkflowSettings.OFF, wiring.workflowSettings("false", "false", "false"));
        assertEquals(WorkflowSettings.OFF, wiring.workflowSettings("", "", ""));
    }

    @Test
    void eachSwitchIsReadFromItsOwnProperty() {
        assertEquals(new WorkflowSettings(true, false, false), wiring.workflowSettings("true", "false", "false"));
        assertEquals(new WorkflowSettings(false, true, false), wiring.workflowSettings("false", "true", "false"));
        assertEquals(new WorkflowSettings(false, false, true), wiring.workflowSettings("false", "false", "true"));
    }

    @Test
    void aTypoStopsTheStartUp() {
        assertTrue(assertThrows(IllegalArgumentException.class, () -> wiring.workflowSettings("tru", "", ""))
                .getMessage().contains("auto-run-tests"));
    }
}
