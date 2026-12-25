package com.acme.shop;

public class NotificationServiceTest {
    public boolean sendWritesAnAuditEntry() {
        return new NotificationService().send("a@example.com").startsWith("audit:");
    }
}
