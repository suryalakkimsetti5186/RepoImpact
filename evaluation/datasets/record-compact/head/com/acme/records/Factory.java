package com.acme.records;

public class Factory {

    public User make() {
        return new User("ada", 36);
    }

    public Point origin() {
        return new Point(0, 0);
    }
}
