package com.acme.shop;

public class CheckoutServiceTest {
    public boolean checkoutChargesForItems() {
        return new CheckoutService().checkout(2) > 0;
    }
}
