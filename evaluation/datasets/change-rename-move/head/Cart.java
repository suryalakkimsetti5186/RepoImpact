public class Cart {

    private Pricing pricing = new Pricing();

    public double checkout() {
        return pricing.calculateTotal(2, 3);
    }
}
