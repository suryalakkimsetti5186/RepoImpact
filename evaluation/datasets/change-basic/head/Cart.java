public class Cart {

    private Pricing pricing = new Pricing();

    public double checkout(double price) {
        return pricing.total(price);
    }

    public double sale(double price) {
        return pricing.total(price) * 0.5;
    }
}
