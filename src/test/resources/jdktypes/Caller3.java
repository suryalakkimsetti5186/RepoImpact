import java.io.StringWriter;

public class Caller3 {
    private final Sink sink = new Sink();

    public void stringWriterIsAnAppendable() {
        StringWriter sw = new StringWriter();
        sink.write("x", sw);
    }

    public void stringIsACharSequence() {
        sink.put("a");
    }

    public void intBoxesToComparable() {
        sink.order(5);
    }

    public void repoClassImplementsAJdkInterface() {
        sink.run(new Task());
    }

    public void mostSpecificJdkAndRepoParameters(Node node) {
        StringWriter sw = new StringWriter();
        sink.write(node, sw);
    }

    public void jdkClassIsNeverARepoClass() {
        StringWriter sw = new StringWriter();
        sink.accept(sw);
    }

    public void unresolvableLibraryParentLeavesItOpen() {
        sink.run(new Weird());
    }
}
