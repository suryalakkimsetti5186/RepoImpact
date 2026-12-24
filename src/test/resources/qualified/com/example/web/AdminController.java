package com.example.web;

import com.example.admin.UserService;

public class AdminController {

    private UserService users = new UserService();

    public void handle() {
        users.save();
    }
}
