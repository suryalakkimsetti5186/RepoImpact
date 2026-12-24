package dsp;

public class Canvas {
    public double total(Shape s) {
        return s.area();
    }

    public double guarded(boolean heavy) {
        if (heavy) {
            return slow();
        }
        return 1.0;
    }

    double slow() {
        return new Square().area();
    }
}
