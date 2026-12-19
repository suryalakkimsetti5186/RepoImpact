package shop;

public class SmsNotifier extends BaseNotifier {

    public SmsNotifier() {
    }

    @Override
    public void send(String message) {
        transmit(message);
    }

    void transmit(String message) {
    }
}
