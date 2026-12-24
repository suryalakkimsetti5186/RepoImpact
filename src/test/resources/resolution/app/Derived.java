package app;

public class Derived extends Base {

    @Override
    protected String name() {
        return "derived";
    }

    @Override
    public String describe() {
        return super.describe() + "!";
    }
}
