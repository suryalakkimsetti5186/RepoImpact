public class NotifierFactory {

    public static Notifier create() {
        return new EmailNotifier();
    }
}
