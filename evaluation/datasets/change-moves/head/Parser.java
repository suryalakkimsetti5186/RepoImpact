public class Parser {
    public String parseB(String raw) {
        String cleaned = raw.trim().toLowerCase();
        String head = cleaned.substring(0, 1);
        return head + cleaned.length();
    }

    public String parseC(String raw) {
        String cleaned = raw.trim().toLowerCase();
        String head = cleaned.substring(0, 1);
        return head + cleaned.length();
    }
}
