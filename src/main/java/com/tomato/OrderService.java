package com.tomato;

import static org.springframework.http.HttpStatus.*;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class OrderService {
    record Item(@NotBlank String name, @Min(1) @Max(100) int qty, @NotNull @Positive BigDecimal price) {}
    record NewOrder(@NotNull Long restaurantId, @NotEmpty List<@Valid Item> items,
                    @NotNull @Min(-90) @Max(90) Double lat, @NotNull @Min(-180) @Max(180) Double lng) {}
    record Order(Long id, Long customerId, Long restaurantId, Long riderId, String status,
                 BigDecimal total, boolean paid) {}

    private static final String SELECT =
        "SELECT id,customer_id,restaurant_id,rider_id,status,total,paid FROM orders ";
    private final JdbcClient db;

    OrderService(JdbcClient db) { this.db = db; }

    @Transactional
    Order create(Jwt user, String key, NewOrder r) {
        require("CUSTOMER".equals(role(user)), FORBIDDEN, "Customers only");
        require(!key.isBlank() && key.length() <= 200, BAD_REQUEST, "Bad Idempotency-Key");
        require(db.sql("SELECT count(*) FROM users WHERE id=? AND role='RESTAURANT'")
            .param(r.restaurantId()).query(Integer.class).single() == 1, BAD_REQUEST, "Unknown restaurant");
        long customer = id(user);
        BigDecimal total = r.items().stream()
            .map(i -> i.price().multiply(BigDecimal.valueOf(i.qty())))
            .reduce(BigDecimal.ZERO, BigDecimal::add);
        db.sql("""
            INSERT INTO orders(customer_id,restaurant_id,total,lat,lng,idem_key,request_body)
            VALUES (?,?,?,?,?,?,?) ON CONFLICT (customer_id,idem_key) DO NOTHING""")
            .params(customer, r.restaurantId(), total, r.lat(), r.lng(), key, r.toString()).update();
        String stored = db.sql("SELECT request_body FROM orders WHERE customer_id=? AND idem_key=?")
            .params(customer, key).query(String.class).single();
        require(stored.equals(r.toString()), UNPROCESSABLE_ENTITY, "Key reused with a different body");
        return db.sql(SELECT + "WHERE customer_id=? AND idem_key=?")
            .params(customer, key).query(Order.class).single();
    }

    Order get(Jwt user, long orderId) {
        Order o = db.sql(SELECT + "WHERE id=?").param(orderId).query(Order.class).optional()
            .orElseThrow(() -> new Errors.ApiException(NOT_FOUND, "Order not found"));
        long me = id(user);
        require("ADMIN".equals(role(user)) || o.customerId() == me || o.restaurantId() == me
            || Objects.equals(o.riderId(), me), NOT_FOUND, "Order not found");
        return o;
    }

    @Transactional
    Order move(Jwt user, long orderId, OrderStatus next) {
        Order o = get(user, orderId);
        OrderStatus current = OrderStatus.valueOf(o.status());
        require(current.canMoveTo(next), CONFLICT, "Illegal transition " + current + " to " + next);
        String role = role(user);
        boolean allowed = "ADMIN".equals(role) || switch (next) {
            case ACCEPTED, READY -> "RESTAURANT".equals(role);
            case PICKED_UP, DELIVERED -> "RIDER".equals(role);
            case CANCELLED -> ("CUSTOMER".equals(role) && current == OrderStatus.PLACED)
                || ("RESTAURANT".equals(role) && current != OrderStatus.READY);
            case PLACED -> false;
        };
        require(allowed, FORBIDDEN, "Your role cannot do this");
        require(next != OrderStatus.ACCEPTED || o.paid(), CONFLICT, "Payment pending");
        require(next != OrderStatus.PICKED_UP || o.riderId() != null, CONFLICT, "No rider assigned");

        // Compare-and-set: a concurrent change makes this update 0 rows.
        int rows = db.sql("UPDATE orders SET status=? WHERE id=? AND status=?")
            .params(next.name(), orderId, current.name()).update();
        require(rows == 1, CONFLICT, "Order changed, retry");

        if (next == OrderStatus.READY)
            db.sql("INSERT INTO jobs(order_id) VALUES (?)").param(orderId).update();
        if (next == OrderStatus.DELIVERED || next == OrderStatus.CANCELLED) {
            // Free capacity held by a pending or accepted offer.
            db.sql("""
                WITH closed AS (UPDATE offers SET status='CLOSED'
                  WHERE order_id=? AND status IN ('PENDING','ACCEPTED') RETURNING rider_id)
                UPDATE users SET load=load-1 WHERE id IN (SELECT rider_id FROM closed)""")
                .param(orderId).update();
            db.sql("DELETE FROM jobs WHERE order_id=?").param(orderId).update();
        }
        return get(user, orderId);
    }

    private static long id(Jwt u) { return Long.parseLong(u.getSubject()); }
    private static String role(Jwt u) { return u.getClaimAsString("role"); }
    private static void require(boolean ok, org.springframework.http.HttpStatus s, String message) {
        if (!ok) throw new Errors.ApiException(s, message);
    }
}
