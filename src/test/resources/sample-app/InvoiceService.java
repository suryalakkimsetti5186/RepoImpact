public class InvoiceService {

    public void generateInvoice() {
        PaymentService payment = new PaymentService();
        double total = payment.calculateTotal();
        System.out.println("Invoice total: " + total);
    }
}
