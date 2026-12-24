package fx;

public class Db {
    public String connect() {
        return Config.load();
    }

    public void reset() {
    }

    public int query(String sql) {
        return sql.length();
    }
}
