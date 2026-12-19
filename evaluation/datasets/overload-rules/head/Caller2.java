public class Caller2 {
    private final Logger2 logger = new Logger2();
    private final Derived2 derived = new Derived2();

    public void varargsNone() {
        logger.log("a");
    }

    public void varargsMany() {
        logger.log("a", 1, 2, 3);
    }

    public void fixedBeforeVarargs() {
        logger.log(3, "m");
    }

    public void sumVarargs() {
        logger.sum(1, 2, 3);
    }

    public void sumFixedWins() {
        logger.sum(1, 2);
    }

    public void wideningBeatsBoxing() {
        logger.pick(5);
    }

    public void byteWidensToLong(byte b) {
        logger.pick(b);
    }

    public void stringIsAnObject() {
        logger.pick("text");
    }

    public void nullToString() {
        logger.nul("x");
    }

    public void nullPicksMostSpecific() {
        logger.nulObj(null);
    }

    public void inheritedString() {
        derived.send("s");
    }

    public void inheritedInt() {
        derived.send(1);
    }

    public void ownDouble() {
        derived.send(2.5);
    }
}
