import java.util.function.Supplier;

public class MultiField {

    private final Service a = new Service();
    private final Result b = a.load();
    private static final Service SHARED = Factory.build();
    private Supplier<Result> lazy = () -> a.load();
    private int plain = 5;
}
