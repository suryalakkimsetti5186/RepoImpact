package com.acme.legacy;

public class Report {

    public String render() {
        new Archive().store();
        return "legacy";
    }
}
