package shop;

import org.junit.jupiter.api.Test;

class OrderServiceTest {
    @Test void createOrder() {
        new OrderService().createOrder("1");
    }

    @Test void cancelOrder() {
        new OrderService().cancelOrder("1");
    }

    @Test void describes() {
        new OrderService().describe();
    }
}
