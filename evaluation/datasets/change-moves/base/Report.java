public class Report {
    public String line(Checkout c) {
        return "total=" + c.total(10);
    }
}
