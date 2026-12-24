import java.util.List;

class Example {
    void caller(List<String> values) {
        values.forEach(this::target);
    }

    void target(String value) {
    }
}
