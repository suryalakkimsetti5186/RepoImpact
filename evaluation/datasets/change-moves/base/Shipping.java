public class Shipping {
    public double quote(double weight, double rate) {
        double base = weight * rate;
        double fuel = base * 0.07;
        return base + fuel;
    }

    public double express(double weight) {
        return quote(weight, 2.5) * 1.5;
    }
}
