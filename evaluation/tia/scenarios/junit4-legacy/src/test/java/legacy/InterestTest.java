package legacy;

import org.junit.Test;

public class InterestTest {
    @Test
    public void appliesInterest() {
        Account a = new Account();
        a.deposit(200);
        new Interest().apply(a, 5);
    }
}
