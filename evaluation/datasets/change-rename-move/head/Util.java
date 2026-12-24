public class Util {

    public String trim(String text, int extra) {
        String trimmed = text.trim();
        String lower = trimmed.toLowerCase();
        return lower + "!";
    }
}
