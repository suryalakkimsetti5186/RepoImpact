public class NestedAnonymous {

    Runnable outer = new Runnable() {
        public void run() {
            Runnable inner = new Runnable() {
                public void run() {
                    deep();
                }
            };
            inner.run();
            shallow();
        }
    };

    Runnable second = new Runnable() {
        public void run() {
            shallow();
        }
    };

    void deep() {
    }

    void shallow() {
    }
}
