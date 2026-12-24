package shop;

public abstract class BaseNotifier implements Notifier {

    protected BaseNotifier() {
        init();
    }

    void init() {
    }

    @Override
    public void send(String message) {
        log(message);
    }

    void log(String message) {
    }
}
