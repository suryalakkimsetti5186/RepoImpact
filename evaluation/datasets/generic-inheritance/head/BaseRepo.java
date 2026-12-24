public abstract class BaseRepo<T> implements Repo<T, Long> {
    public void save(T t) {
        log(t);
    }

    void log(Object o) {
    }
}
