package fx;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DbTest {
    private Db db;

    @BeforeEach void setUp() {
        db = new Db();
        db.connect();
    }

    @AfterEach void tearDown() {
        db.reset();
    }

    @Test void queries() {
        db.query("select 1");
    }

    @Test void queriesTwice() {
        db.query("a");
        db.query("b");
    }
}
