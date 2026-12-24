package shop;

import org.junit.jupiter.api.Test;

class OrderControllerTest {
    @Test void place() {
        new OrderController().place("1");
    }

    @Test void cancel() {
        new OrderController().cancel("1");
    }
}
