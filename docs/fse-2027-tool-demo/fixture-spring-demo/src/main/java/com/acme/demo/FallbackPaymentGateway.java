package com.acme.demo;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(prefix = "routing.fallback", name = "enabled", havingValue = "true")
public class FallbackPaymentGateway implements PaymentGateway {

    @Override
    public String routePayment(String orderId, long amountCents) {
        return "FALLBACK:" + orderId + ":" + amountCents;
    }
}
