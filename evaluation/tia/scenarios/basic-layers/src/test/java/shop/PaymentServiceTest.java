package shop;

import org.junit.jupiter.api.Test;

class PaymentServiceTest {
    private final PaymentService svc = new PaymentService();

    @Test void processPayment() {
        svc.processPayment("1");
    }

    @Test void refund() {
        svc.refund("1");
    }

    @Test void lookup() {
        svc.lookup("1");
    }
}
