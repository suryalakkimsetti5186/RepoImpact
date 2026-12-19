package fx;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class MailerTest {
    private final String settings = Config.load();

    @BeforeAll static void warm() {
        Cache.clear();
    }

    @Test void sends() {
        new Mailer().send("a@b");
    }

    @Test void sendsAgain() {
        new Mailer().send("c@d");
    }
}
