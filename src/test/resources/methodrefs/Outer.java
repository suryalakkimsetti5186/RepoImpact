import java.util.List;

class Outer {
    void work(String s) {
    }

    class Inner {
        void go(List<String> values) {
            values.forEach(Outer.this::work);
        }
    }
}
