public class Checkout {
    private final Shipping shipping = new Shipping();

    public double total(double amount) {
        return amount + shipping.quote(amount, 1.0) + new Levy().rate("US");
    }
}
