package com.acme.demo;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class OrderRoutingService {

    private final PaymentGateway paymentGateway;

    @Autowired
    private AuditReceiptSink auditReceiptSink;

    public OrderRoutingService(PaymentGateway paymentGateway) {
        this.paymentGateway = paymentGateway;
    }

    public String submitOrder(String orderId, long amountCents) {
        String routed = paymentGateway.routePayment(orderId, amountCents);
        return routed + "|" + auditReceiptSink.record(orderId, amountCents);
    }
}
