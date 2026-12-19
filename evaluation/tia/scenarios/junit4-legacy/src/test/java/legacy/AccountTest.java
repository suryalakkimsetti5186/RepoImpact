package legacy;

import org.junit.Test;

public class AccountTest extends BaseAccountTest {
    @Test
    public void withdraws() {
        account.withdraw(10);
    }

    @Test
    public void deposits() {
        account.deposit(5);
    }
}
