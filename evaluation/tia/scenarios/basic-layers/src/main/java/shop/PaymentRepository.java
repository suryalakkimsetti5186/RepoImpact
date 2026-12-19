package shop;

import java.util.ArrayList;
import java.util.List;

public class PaymentRepository {
    private final List<String> rows = new ArrayList<>();

    public void save(String id) {
        rows.add(id);
    }

    public void delete(String id) {
        rows.remove(id);
    }

    public boolean find(String id) {
        return rows.contains(id);
    }
}
