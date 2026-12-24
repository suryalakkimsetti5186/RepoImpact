public class Pricing {

    public double computeTotal(double price, int quantity) {
        double subtotal = price * quantity;
        double tax = subtotal * 0.18;
        return subtotal + tax;
    }

    public double fee(double amount) {
        double rate = 0.1;
        double charge = amount * rate;
        return amount + charge;
    }
}
