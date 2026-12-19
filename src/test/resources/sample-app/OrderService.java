public class OrderService {

    private Notifier notifier;

    public void placeOrder() {
        PaymentService payment = new PaymentService();
        payment.calculateTotal();
        notifier.send("order placed");
    }

    public void notifyUser() {
        // receiver is a method-call result, so its type cannot be resolved from the source alone
        NotifierFactory.create().send("hello");
    }
}
