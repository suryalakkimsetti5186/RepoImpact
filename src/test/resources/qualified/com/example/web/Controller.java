package com.example.web;

import com.example.service.UserService;

public class Controller {

    private UserService users;

    public void handle() {
        users.save();
    }

    public void handleById() {
        users.save(7);
    }
}
