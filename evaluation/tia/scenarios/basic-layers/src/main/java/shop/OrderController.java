package shop;

public class OrderController {
    private final OrderService orders = new OrderService();

    public void place(String id) {
        orders.createOrder(id);
    }

    public void cancel(String id) {
        orders.cancelOrder(id);
    }
}
