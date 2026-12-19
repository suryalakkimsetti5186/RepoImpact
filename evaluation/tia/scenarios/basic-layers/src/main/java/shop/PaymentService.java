package shop;

public class PaymentService {
    private final PaymentRepository repo = new PaymentRepository();

    public void processPayment(String id) {
        repo.save(id);
    }

    public void refund(String id) {
        repo.delete(id);
    }

    public boolean lookup(String id) {
        return repo.find(id);
    }

    public int audit() {
        return 0;
    }
}
