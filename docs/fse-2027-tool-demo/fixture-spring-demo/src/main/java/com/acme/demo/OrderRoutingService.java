package com.acme.demo;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class OrderRoutingService {

    @Autowired
    private PaymentGateway paymentGateway;

    public String submitOrder(String orderId, long amountCents) {
        return paymentGateway.routePayment(orderId, amountCents);
    }
}
