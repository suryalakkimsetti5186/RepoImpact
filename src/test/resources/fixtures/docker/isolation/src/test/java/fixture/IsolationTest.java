package fixture;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;

/** Passes only in a fresh container: nothing written by an earlier run may be visible. */
class IsolationTest {
    @Test void startsCleanAndLeavesMarkers() throws Exception {
        for (String dir : new String[] {"/tmp", "/home/runner", "/work"}) {
            assertFalse(Files.exists(Path.of(dir, "ri-marker")), "state from an earlier run leaked into " + dir);
        }
        for (String dir : new String[] {"/tmp", "/home/runner", "/work"}) {
            Files.writeString(Path.of(dir, "ri-marker"), "run");
        }
        Files.writeString(Path.of("/work/pom.xml"), "<project>tampered</project>");
    }
}
