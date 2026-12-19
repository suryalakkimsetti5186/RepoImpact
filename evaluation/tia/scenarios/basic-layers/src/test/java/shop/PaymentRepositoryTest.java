package shop;

import org.junit.jupiter.api.Test;

class PaymentRepositoryTest {
    @Test void saves() {
        new PaymentRepository().save("1");
    }

    @Test void deletes() {
        PaymentRepository r = new PaymentRepository();
        r.save("1");
        r.delete("1");
    }

    @Test void finds() {
        new PaymentRepository().find("1");
    }
}
