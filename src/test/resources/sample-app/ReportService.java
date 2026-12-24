public class ReportService {

    private InvoiceService invoiceService;

    public void monthlyReport() {
        invoiceService.generateInvoice();
    }
}
