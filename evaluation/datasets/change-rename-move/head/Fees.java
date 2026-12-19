public class Fees {

    public double fee(double amount) {
        double rate = 0.1;
        double charge = amount * rate;
        return amount + charge;
    }
}
