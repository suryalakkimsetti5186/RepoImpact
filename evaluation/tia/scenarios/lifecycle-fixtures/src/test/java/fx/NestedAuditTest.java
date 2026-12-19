package fx;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class NestedAuditTest {
    private Audit audit;

    @BeforeEach void outerSetUp() {
        audit = new Audit();
        Cache.size();
    }

    @Test void outerOnly() {
        audit.log("outer");
    }

    @Nested class WhenLoggedIn {
        private Db db;

        @BeforeEach void innerSetUp() {
            db = new Db();
        }

        @Test void inner() {
            db.query("q");
        }
    }
}
