public class Pricing {

    public double total(double price) {
        return price + tax(price);
    }

    public double tax(double price) {
        return price * 0.18;
    }

    public double shipping(double weight) {
        double base = 5.0;
        return base + weight * 0.5;
    }
}
