package com.acme.demo;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

@Service
@Profile("primary")
public class PrimaryPaymentGateway implements PaymentGateway {

    @Override
    public String routePayment(String orderId, long amountCents) {
        return "PRIMARY:" + orderId + ":" + amountCents;
    }
}
