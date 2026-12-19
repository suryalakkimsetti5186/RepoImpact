public class Parser {
    public String parseA(String raw) {
        String cleaned = raw.trim().toLowerCase();
        String head = cleaned.substring(0, 1);
        return head + cleaned.length();
    }
}
