package shop;

public class OrderService {
    private final PaymentService payments = new PaymentService();

    public void createOrder(String id) {
        payments.processPayment(id);
    }

    public void cancelOrder(String id) {
        payments.refund(id);
    }

    public String describe() {
        return "order";
    }
}
