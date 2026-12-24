package com.acme.billing;

import com.acme.common.Tax;

public class Invoice {

    public double total() {
        return compute();
    }

    private double compute() {
        return Tax.rate();
    }

    public double sum(Line line) {
        return line.amount() + total();
    }

    public static class Line {
        public double amount() {
            return 1;
        }
    }
}
