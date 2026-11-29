package com.acme.demo;

public interface PaymentGateway {
    String routePayment(String orderId, long amountCents);
}
