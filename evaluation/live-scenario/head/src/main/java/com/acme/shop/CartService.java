package com.acme.shop;

public class CartService {
    private final PricingService pricing = new PricingService();

    public int total(int quantity) {
        return pricing.basePrice(quantity);
    }
}
