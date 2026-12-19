public class Client {

    private Printer printer;
    private int count;

    public void withString() {
        printer.print("hello");
    }

    public void withIntLiteral() {
        printer.print(42);
    }

    public void withDoubleLiteral() {
        printer.print(3.5);
    }

    public void withLocalInt() {
        int n = 1;
        printer.print(n);
    }

    public void withIntField() {
        printer.print(count);
    }

    public void withItem() {
        Item i = new Item();
        printer.print(i);
    }

    public void withSpecial() {
        printer.print(new Special());
    }

    public void withConcatenation() {
        printer.print("total: " + count);
    }

    public void withCastNull() {
        printer.print((Item) null);
    }

    public void withMethodCallResult(Item other) {
        // the argument's type comes from the return type of toString()
        printer.print(other.toString());
    }

    public void withOpaqueResult(Item other) {
        // getClass() is not declared in the repository and the heuristic does not know its type
        printer.print(other.getClass());
    }
}
