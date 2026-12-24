package legacy;

import org.junit.Before;
import org.junit.Test;

public abstract class BaseAccountTest {
    protected Account account;

    @Before
    public void openAccount() {
        account = new Account();
        account.deposit(100);
    }

    @Test
    public void startsWithDeposit() {
        account.balance();
    }
}
