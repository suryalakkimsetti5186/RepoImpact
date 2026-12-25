package com.acme.shop;

public class AuditService {
    public String log(String message) {
        return "audit:" + message;
    }
}
