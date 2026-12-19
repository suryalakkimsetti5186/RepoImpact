public class Cart {

    private Pricing pricing = new Pricing();

    public double checkout() {
        return pricing.computeTotal(2, 3);
    }
}
