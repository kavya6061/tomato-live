package com.tomato;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/orders")
class OrderController {
    record StatusChange(@NotNull OrderStatus status) {}
    private final OrderService orders;

    OrderController(OrderService orders) { this.orders = orders; }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    OrderService.Order create(@AuthenticationPrincipal Jwt user,
                              @RequestHeader("Idempotency-Key") String key,
                              @Valid @RequestBody OrderService.NewOrder body) {
        return orders.create(user, key, body);
    }

    @GetMapping("/{id}")
    OrderService.Order get(@AuthenticationPrincipal Jwt user, @PathVariable("id") long id) {
        return orders.get(user, id);
    }

    @PostMapping("/{id}/status")
    OrderService.Order status(@AuthenticationPrincipal Jwt user, @PathVariable("id") long id,
                              @Valid @RequestBody StatusChange body) {
        return orders.move(user, id, body.status());
    }
}
