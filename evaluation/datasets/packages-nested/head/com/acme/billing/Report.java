package com.acme.billing;

public class Report {

    public String render() {
        Invoice invoice = new Invoice();
        return "total " + invoice.total();
    }
}
