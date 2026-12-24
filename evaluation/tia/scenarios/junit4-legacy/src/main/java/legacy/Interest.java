package legacy;

public class Interest {
    public long apply(Account account, int percent) {
        long extra = account.balance() * percent / 100;
        account.deposit(extra);
        return extra;
    }
}
