import java.io.StringWriter;
import java.io.Writer;
import java.lang.reflect.Type;

public class Sink {
    public void write(Object o, Type t) {
    }

    public void write(Object o, Appendable out) {
    }

    public void write(Node n, Writer w) {
    }

    public void put(CharSequence s) {
    }

    public void put(Number n) {
    }

    public void order(Comparable<?> c) {
    }

    public void order(Appendable a) {
    }

    public void run(Runnable r) {
    }

    public void run(Appendable a) {
    }

    public void accept(Node n) {
    }

    public void accept(Writer w) {
    }
}
