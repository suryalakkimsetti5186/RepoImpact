public class AnonymousExample {

    Runnable task = new Runnable() {
        @Override
        public void run() {
            helper();
        }
    };

    void helper() {
    }
}
