package init;

public class Holder {
    static final String NAME = "holder";
    static final Object REG = build();

    static {
        boot();
    }

    static Object build() {
        return new Object();
    }

    static void boot() {
    }
}
