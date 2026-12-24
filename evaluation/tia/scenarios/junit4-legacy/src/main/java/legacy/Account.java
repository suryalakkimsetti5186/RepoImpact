package legacy;

public class Account {
    private long balance;

    public void deposit(long amount) {
        balance += amount;
    }

    public void withdraw(long amount) {
        balance -= amount;
    }

    public long balance() {
        return balance;
    }
}
