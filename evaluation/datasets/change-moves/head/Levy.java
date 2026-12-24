public class Levy {
    public double rate(String country) {
        double standard = 0.2;
        double reduced = standard / 2;
        return country.equals("US") ? reduced : standard;
    }
}
