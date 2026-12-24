public class Report {

    private Cart cart = new Cart();

    public String summary() {
        return String.valueOf(cart.checkout(1));
    }
}
