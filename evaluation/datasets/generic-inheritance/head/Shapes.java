import java.util.ArrayList;
import java.util.List;

public class Shapes {
    public String describeAll(List<Shape> shapes) {
        StringBuilder sb = new StringBuilder();
        for (Shape s : shapes) {
            sb.append(s.describe()).append(s.area());
        }
        return sb.toString();
    }

    public double build() {
        Shape s = new Square();
        Cube c = new Cube(2);
        return s.area() + c.volume() + c.area();
    }

    public String inherited() {
        return new Cube(3).label();
    }
}
