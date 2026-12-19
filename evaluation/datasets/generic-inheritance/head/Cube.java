public class Cube extends Square {
    public Cube(double side) {
        super(side);
    }

    public double volume() {
        return area() * 2;
    }

    public String label() {
        return describe();
    }
}
