package com.acme.shop;

public class ReportService {
    private final CheckoutService checkout = new CheckoutService();

    public String dailyReport() {
        return "revenue=" + checkout.checkout(3);
    }
}
