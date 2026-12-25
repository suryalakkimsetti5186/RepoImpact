package com.acme.shop;

public class CheckoutService {
    private final CartService cart = new CartService();

    public int checkout(int quantity) {
        return cart.total(quantity);
    }
}
