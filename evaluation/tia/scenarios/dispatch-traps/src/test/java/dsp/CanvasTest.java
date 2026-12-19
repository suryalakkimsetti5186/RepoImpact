package dsp;

import org.junit.jupiter.api.Test;

class CanvasTest {
    @Test void totalCircle() {
        new Canvas().total(new Circle());
    }

    @Test void totalSquare() {
        new Canvas().total(new Square());
    }

    @Test void guardedLight() {
        new Canvas().guarded(false);
    }

    @Test void guardedHeavy() {
        new Canvas().guarded(true);
    }
}
