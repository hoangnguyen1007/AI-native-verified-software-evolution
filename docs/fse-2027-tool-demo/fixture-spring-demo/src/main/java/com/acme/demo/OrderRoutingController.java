package com.acme.demo;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/orders")
public class OrderRoutingController {

    private final OrderRoutingService orderRoutingService;

    public OrderRoutingController(OrderRoutingService orderRoutingService) {
        this.orderRoutingService = orderRoutingService;
    }

    @PostMapping
    public String createOrder(@RequestParam String orderId, @RequestParam long amountCents) {
        return orderRoutingService.submitOrder(orderId, amountCents);
    }
}
