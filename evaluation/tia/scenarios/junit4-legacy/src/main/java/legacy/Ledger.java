package legacy;

import java.util.ArrayList;
import java.util.List;

public class Ledger {
    private final List<String> entries = new ArrayList<>();

    public void record(Account account, String note) {
        entries.add(note + ":" + account.balance());
    }

    public int size() {
        return entries.size();
    }
}
