package com.acme.app;

import com.acme.billing.Invoice;
import com.acme.billing.Report;

public class Main {

    public void run() {
        new Report().render();
    }

    public void runLegacy() {
        new com.acme.legacy.Report().render();
    }

    public void invoice() {
        Invoice invoice = new Invoice();
        Invoice.Line line = new Invoice.Line();
        invoice.sum(line);
    }
}
