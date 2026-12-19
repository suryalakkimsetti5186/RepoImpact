package app;

public enum Level {
    LOW(1),
    HIGH(10);

    private final int weight;

    Level(int weight) {
        this.weight = weight;
    }

    public int weight() {
        return weight;
    }
}
