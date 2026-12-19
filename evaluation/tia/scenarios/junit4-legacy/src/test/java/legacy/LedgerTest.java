package legacy;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class LedgerTest {
    private Ledger ledger;

    @Before
    public void setUp() {
        ledger = new Ledger();
    }

    @After
    public void tearDown() {
        ledger.size();
    }

    private Account funded() {
        Account a = new Account();
        a.deposit(1);
        return a;
    }

    @Test
    public void records() {
        ledger.record(funded(), "x");
    }

    @Test
    public void empty() {
        new Account().balance();
    }
}
