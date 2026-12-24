package com.acme.records;

public record User(String name, int age) {

    static int created;

    public User {
        if (age < 0) {
            throw new IllegalArgumentException();
        }
        validate(name);
        register();
    }

    public User(String name) {
        this(name, 0);
    }

    void validate(String name) {
        System.out.println(name);
    }

    static void register() {
        created++;
    }

    public String describe() {
        return name + age;
    }
}
