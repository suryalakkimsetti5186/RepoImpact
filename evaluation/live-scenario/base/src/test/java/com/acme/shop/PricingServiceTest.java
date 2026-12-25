package com.acme.shop;

public class PricingServiceTest {
    public boolean basePriceIsPositive() {
        return new PricingService().basePrice(2) > 0;
    }

    public boolean shippingIsFreeForBigOrders() {
        return new PricingService().shippingFee(6) == 0;
    }
}
