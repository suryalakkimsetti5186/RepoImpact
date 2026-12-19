public abstract class Adapter {
    public abstract String read(String s);

    public Adapter safe() {
        return new Adapter() {
            public String read(String s) {
                return s == null ? null : Adapter.this.read(s);
            }
        };
    }
}
