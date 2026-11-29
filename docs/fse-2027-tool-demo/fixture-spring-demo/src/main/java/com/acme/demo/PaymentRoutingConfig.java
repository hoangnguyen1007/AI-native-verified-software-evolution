package com.acme.demo;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class PaymentRoutingConfig {

    @Bean
    @ConditionalOnProperty(name = "routing.fallback.enabled", havingValue = "true")
    public @Nullable PaymentGateway fallbackGateway() {
        return null;
    }

    @Bean
    @ConditionalOnMissingBean(PaymentGateway.class)
    public PaymentGateway primaryGateway() {
        return (orderId, amountCents) -> "PRIMARY:" + orderId + ":" + amountCents;
    }
}
