package app;

public abstract class Base {

    protected String name() {
        return "base";
    }

    public String describe() {
        return "I am " + name();
    }

    public static Base create() {
        return new Derived();
    }
}
