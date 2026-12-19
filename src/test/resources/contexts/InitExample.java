public class InitExample {

    static {
        initializeStatic();
    }

    {
        initializeInstance();
    }

    InitExample() {
    }

    InitExample(int x) {
        this();
    }

    static void initializeStatic() {
    }

    void initializeInstance() {
    }
}
