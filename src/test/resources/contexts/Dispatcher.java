public class Dispatcher {

    private final Listener listener = new Listener() {
        @Override
        public void on() {
            react();
        }
    };

    void fire() {
        listener.on();
    }

    void react() {
    }
}
