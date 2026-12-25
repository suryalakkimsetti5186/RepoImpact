package com.acme.shop;

public class PricingService {
    public int basePrice(int quantity) {
        int unit = quantity >= 10 ? 8 : 10;
        return quantity * unit;
    }

    public int shippingFee(int quantity) {
        return quantity > 5 ? 0 : 7;
    }
}
