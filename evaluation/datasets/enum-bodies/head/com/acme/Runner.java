package com.acme;

public class Runner {

    public int run(Operation op) {
        return op.execute(1, 2);
    }

    public int viaAdd() {
        return Operation.ADD.execute(3, 4);
    }
}
