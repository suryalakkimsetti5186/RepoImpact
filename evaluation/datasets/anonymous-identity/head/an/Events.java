package an;

public class Events {

    private final Handler first = new Handler() {
        public void handle(String s) {
            Audit.record(s);
        }
    };

    private final Handler second = new Handler() {
        public void handle(String s) {
            Counter.bump();
        }
    };

    public void register() {
        Handler a = new Handler() {
            public void handle(String s) {
                Audit.record("a" + s);
            }
        };
        Handler b = new Handler() {
            public void handle(String s) {
                Counter.bump();
            }
        };
        a.handle("x");
        b.handle("y");
    }

    public void nested() {
        Handler outer = new Handler() {
            public void handle(String s) {
                Handler inner = new Handler() {
                    public void handle(String t) {
                        Counter.bump();
                    }
                };
                inner.handle(s);
            }
        };
        outer.handle("z");
    }

    public void fire(Handler h) {
        h.handle("q");
        first.handle("w");
    }
}
