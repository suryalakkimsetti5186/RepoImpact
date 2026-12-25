package com.acme.shop;

public class NotificationService {
    private final AuditService audit = new AuditService();

    public String send(String to) {
        return audit.log("sent to " + to);
    }
}
