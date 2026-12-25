package com.acme.shop;

public class PricingService {
    public int basePrice(int quantity) {
        return quantity * 10;
    }

    public int shippingFee(int quantity) {
        return quantity > 5 ? 0 : 7;
    }
}
