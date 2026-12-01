package com.acme.demo;

import org.jspecify.annotations.Nullable;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class PaymentRoutingConfig {

    @Bean
    @Nullable
    public AuditReceiptSink auditReceiptSink() {
        return null;
    }
}
