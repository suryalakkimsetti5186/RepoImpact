public interface Repo<T, ID> {
    T find(ID id);

    void save(T t);
}
