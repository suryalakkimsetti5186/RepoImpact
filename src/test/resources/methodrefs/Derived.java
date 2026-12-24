class Derived extends Base {
    @Override
    void hello() {
    }

    Runnable viaSuper() {
        return super::hello;
    }

    Runnable viaThis() {
        return this::hello;
    }
}
