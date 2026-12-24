package shop;

import org.junit.jupiter.api.Test;

class CheckoutFlowTest {
    @Test void placeThenLookup() {
        OrderController c = new OrderController();
        c.place("1");
        new PaymentService().lookup("1");
    }
}
