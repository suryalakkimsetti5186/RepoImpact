package dsp;

import org.junit.jupiter.api.Test;

class PluginTest {
    @Test void hookByReflection() throws Exception {
        Plugin.class.getDeclaredMethod("hook").invoke(new Plugin());
    }

    @Test void untouchedDirect() {
        new Plugin().untouched();
    }
}
