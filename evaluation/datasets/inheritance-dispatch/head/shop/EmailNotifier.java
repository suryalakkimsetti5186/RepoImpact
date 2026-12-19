package shop;

public class EmailNotifier extends BaseNotifier {

    public EmailNotifier(String host) {
        super();
        connect(host);
    }

    void connect(String host) {
    }

    @Override
    public void send(String message) {
        super.send(message);
        deliver(message);
    }

    void deliver(String message) {
    }
}
