package com.example.admin;

public class UserService {

    public void save() {
    }

    public void delegate() {
        com.example.service.UserService regular = new com.example.service.UserService();
        regular.save(5);
        regular.save("x");
        save();
    }
}
