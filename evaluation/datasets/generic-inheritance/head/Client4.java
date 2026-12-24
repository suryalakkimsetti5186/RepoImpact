public class Client4 {
    private UserRepo repo = new UserRepo();

    public void direct(User u) {
        repo.save(u);
    }

    public void directFind() {
        repo.find(1L);
    }

    public void viaInterface(Repo<User, Long> r) {
        r.find(1L);
    }

    public void viaInterfaceSave(Repo<User, Long> r, User u) {
        r.save(u);
    }

    public void boundedPut(Box<Integer> b) {
        b.put(5);
    }

    public void subclassPut(IntBox b) {
        b.put(5);
    }

    public void printStringOverload(Printer<Integer> p) {
        p.out("x");
    }

    public void encodeObject(Encoder e, Object o) {
        e.encode(o);
    }
}
