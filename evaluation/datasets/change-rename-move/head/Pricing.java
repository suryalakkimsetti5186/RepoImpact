public class Pricing {

    public double calculateTotal(double price, int quantity) {
        double subtotal = price * quantity;
        double tax = subtotal * 0.18;
        return subtotal + tax;
    }
}
