package app;

public class Square implements Shape {

    private final double s;

    public Square(double s) {
        this.s = s;
    }

    @Override
    public double area() {
        return s * s;
    }

    @Override
    public String label() {
        return "square";
    }
}
