package init;

public class Client {
    public Plain make() {
        return new Plain();
    }

    public String constant() {
        return Holder.NAME;
    }

    public Object registry() {
        return Holder.REG;
    }
}
