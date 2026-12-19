package ctx;

import java.util.List;
import java.util.function.Supplier;

public class Worker {

    static {
        Registry.register("worker");
    }

    private final Helper helper = new Helper();

    private final String name = helper.label();

    {
        prepare();
    }

    private final Task task = new Task() {
        @Override
        public void run() {
            helper.work();
            finish();
        }
    };

    Supplier<String> supplier = () -> helper.label();

    void prepare() {
    }

    void finish() {
    }

    void record(Integer value) {
    }

    void execute() {
        Runnable r = this::finish;
        r.run();
        task.run();
    }

    void each(List<Integer> values) {
        values.forEach(v -> record(v));
    }

    void nested() {
        Task outer = new Task() {
            @Override
            public void run() {
                Task inner = new Task() {
                    @Override
                    public void run() {
                        finish();
                    }
                };
                inner.run();
            }
        };
        outer.run();
    }
}
