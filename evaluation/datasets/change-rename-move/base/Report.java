public class Report {

    private Cart cart = new Cart();

    public String line() {
        return cart.checkout() + "";
    }
}
