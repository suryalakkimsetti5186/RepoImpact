package fx;

import org.junit.jupiter.api.Test;

class PlainTest {
    @Test void mathOnly() {
        int x = 1 + 1;
    }

    @Test void callsAudit() {
        new Audit().log("p");
    }
}
