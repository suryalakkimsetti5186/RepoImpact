package app;

import java.util.ArrayList;
import java.util.List;

public class Service {

    private final Calculator calc;
    private final List<Shape> shapes = new ArrayList<>();

    public Service() {
        this(new Calculator());
    }

    public Service(Calculator calc) {
        this.calc = calc;
    }

    public void overloads() {
        calc.add(1, 2);
        calc.add(1.5, 2.5);
        calc.add("a", "b");
        calc.add(1, 2.5);
    }

    public void staticAndGeneric() {
        Calculator.twice(2);
        calc.max(3, 4);
    }

    public void interfaces() {
        Shape s = new Circle(2);
        s.area();
        s.label();
    }

    public void inheritance() {
        Base b = Base.create();
        b.describe();
    }

    public void lambdas() {
        shapes.forEach(sh -> sh.area());
        shapes.stream().map(x -> x.label()).forEach(System.out::println);
    }

    public void methodReferences() {
        shapes.stream().map(Shape::area).forEach(a -> helper());
        shapes.forEach(this::describe);
    }

    public void chained() {
        Box<Circle> box = new Box<Circle>(new Circle(1));
        box.map(c -> c.area()).get();
    }

    public void chainedInference() {
        // diamond plus a lambda: the type of c has to be inferred through the whole chain
        new Box<>(new Circle(1)).map(c -> c.area()).get();
    }

    public void anonymousClass() {
        Runnable r = new Runnable() {
            @Override
            public void run() {
                helper();
            }
        };
        r.run();
    }

    public void enums() {
        Level.HIGH.weight();
    }

    private void helper() {
    }

    private void describe(Shape s) {
    }
}
