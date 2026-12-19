public class Util {

    public String trim(String text) {
        String trimmed = text.trim();
        String lower = trimmed.toLowerCase();
        return lower + "!";
    }
}
