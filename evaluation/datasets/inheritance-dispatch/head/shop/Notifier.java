package shop;

public interface Notifier {

    void send(String message);

    default void sendTwice(String message) {
        send(message);
        send(message);
    }
}
