package fixture;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SlowTest {
    @Test void sleepsForTwoMinutes() throws Exception { Thread.sleep(120_000); }
}
