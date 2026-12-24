import java.util.List;
import java.util.function.Supplier;

class Refs {
    void viaStatic(List<String> values) {
        values.forEach(Util::stat);
    }

    void viaInstance(Util u, List<String> values) {
        values.forEach(u::inst);
    }

    void chained(List<String> values, Example ex) {
        values.stream().map(String::trim).forEach(ex::target);
    }

    void insideLambda(List<List<String>> lists, Example ex) {
        lists.forEach(l -> l.forEach(ex::target));
    }

    Supplier<Widget> constructorReference() {
        return Widget::new;
    }

    void overloaded(List<String> values, Util u) {
        values.forEach(u::clash);
    }
}
