public class PaymentService {

    private double price = 100;
    private int quantity = 2;

    public double calculateTotal() {
        return price * quantity;
    }
}
