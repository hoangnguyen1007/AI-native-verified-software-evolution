package com.acme.demo;

public final class AuditReceiptSink {
    public String record(String orderId, long amountCents) {
        return "RECEIPT:" + orderId + ":" + amountCents;
    }
}
