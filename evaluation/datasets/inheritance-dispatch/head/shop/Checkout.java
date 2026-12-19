package shop;

public class Checkout {

    private final Notifier notifier;

    public Checkout(Notifier notifier) {
        this.notifier = notifier;
    }

    public void complete() {
        notifier.send("done");
    }

    public void completeTwice() {
        notifier.sendTwice("done");
    }

    public void email() {
        EmailNotifier email = new EmailNotifier("smtp");
        email.send("hello");
    }

    void print(int number) {
    }

    void print(String text) {
    }

    void show() {
        print(1);
        print("a");
    }
}
