package com.example.service;

public class UserService {

    public void save() {
    }

    public void save(int id) {
    }

    public void save(String name) {
    }

    public static class Audit {
        public void record() {
        }
    }

    public void saveAudited() {
        Audit audit = new Audit();
        audit.record();
        save();
    }
}
