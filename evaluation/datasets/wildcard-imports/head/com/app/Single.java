package com.app;

import com.alpha.*;
import com.gamma.*;

public class Single {
    public String go(Helpers h, com.alpha.Formatter f) {
        return f.format("x");
    }

    public String viaWildcard(Helpers h) {
        return Helpers.shout("x");
    }
}
