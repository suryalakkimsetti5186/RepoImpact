public class Pricing {

    public double total(double price) {
        return price + tax(price);
    }

    public double tax(double price) {
        return price * 0.2;
    }

    public double discount(double price) {
        return price * 0.9;
    }
}
