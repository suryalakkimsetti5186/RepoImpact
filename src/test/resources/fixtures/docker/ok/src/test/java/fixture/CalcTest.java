package fixture;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CalcTest {
    @Test void adds() { assertEquals(5, new Calc().add(2, 3)); }
    @Test void addsNegative() { assertEquals(-1, new Calc().add(2, -3)); }
}
