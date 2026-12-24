public class Checkout {
    private final Shipping shipping = new Shipping();
    private final Tax tax = new Tax();

    public double total(double amount) {
        return amount + shipping.quote(amount, 1.0) + tax.rate("US");
    }
}
