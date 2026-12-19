package init;

public class Grand {
    int g = grandValue();

    static {
        gs();
    }

    int grandValue() {
        return 1;
    }

    static void gs() {
    }
}
