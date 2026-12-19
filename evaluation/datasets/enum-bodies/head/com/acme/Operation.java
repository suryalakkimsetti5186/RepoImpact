package com.acme;

public enum Operation {

    ADD {
        @Override
        public int execute(int a, int b) {
            return calculate(a, b);
        }
    },
    MULTIPLY {
        @Override
        public int execute(int a, int b) {
            return helper(a) * b;
        }

        int helper(int a) {
            return calculate(a, a);
        }
    },
    NEGATE {
        @Override
        public int execute(int a, int b) {
            return fallback(a);
        }
    };

    public abstract int execute(int a, int b);

    int calculate(int a, int b) {
        return a + b;
    }

    public int fallback(int a) {
        return a;
    }
}
