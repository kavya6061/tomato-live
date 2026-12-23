package com.tomato;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
class TrackingController {
    private static final double METRES_PER_SECOND = 20_000 / 3600.0; // assumed 20 km/h

    record Trip(String status, Long riderId, double dropLat, double dropLng, double pickLat, double pickLng) {}

    private static class Subscriber {
        final long orderId;
        final SseEmitter emitter = new SseEmitter(30 * 60_000L);
        Map<String, Object> last;
        Subscriber(long orderId) { this.orderId = orderId; }
    }

    private final List<Subscriber> subscribers = new CopyOnWriteArrayList<>();
    private final OrderService orders;
    private final JdbcClient db;
    private final StringRedisTemplate redis;

    TrackingController(OrderService orders, JdbcClient db, StringRedisTemplate redis) {
        this.orders = orders; this.db = db; this.redis = redis;
    }

    @GetMapping(value = "/api/orders/{id}/track", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter track(@AuthenticationPrincipal Jwt user, @PathVariable("id") long id) {
        orders.get(user, id); // same access rule as reading the order
        Subscriber s = new Subscriber(id);
        s.emitter.onCompletion(() -> subscribers.remove(s));
        s.emitter.onTimeout(() -> subscribers.remove(s));
        s.emitter.onError(e -> subscribers.remove(s));
        subscribers.add(s);
        return s.emitter;
    }

    @Scheduled(fixedDelay = 1000)
    void push() {
        for (Subscriber s : subscribers) {
            try {
                Map<String, Object> now = snapshot(s.orderId);
                if (!now.equals(s.last)) {
                    s.emitter.send(SseEmitter.event().name("update").data(now, MediaType.APPLICATION_JSON));
                    s.last = now;
                } else {
                    s.emitter.send(SseEmitter.event().comment("ping"));
                }
                Object status = now.get("status");
                if ("DELIVERED".equals(status) || "CANCELLED".equals(status)) {
                    subscribers.remove(s);
                    s.emitter.complete();
                }
            } catch (IOException | IllegalStateException e) {
                subscribers.remove(s); // client went away
            }
        }
    }

    private Map<String, Object> snapshot(long orderId) {
        Trip t = db.sql("""
            SELECT o.status, o.rider_id, o.lat AS drop_lat, o.lng AS drop_lng,
                   COALESCE(u.lat,o.lat) AS pick_lat, COALESCE(u.lng,o.lng) AS pick_lng
            FROM orders o JOIN users u ON u.id=o.restaurant_id WHERE o.id=?""")
            .param(orderId).query(Trip.class).single();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("orderId", orderId);
        out.put("status", t.status());
        out.put("riderId", t.riderId());
        out.put("rider", null);
        out.put("etaSeconds", null);
        if (t.riderId() == null || "DELIVERED".equals(t.status()) || "CANCELLED".equals(t.status())) return out;

        var positions = redis.opsForGeo().position("riders:geo", String.valueOf(t.riderId()));
        if (positions == null || positions.isEmpty() || positions.get(0) == null) return out;
        Point at = positions.get(0);
        double metres = "PICKED_UP".equals(t.status())
            ? distance(at.getY(), at.getX(), t.dropLat(), t.dropLng())
            : distance(at.getY(), at.getX(), t.pickLat(), t.pickLng())
              + distance(t.pickLat(), t.pickLng(), t.dropLat(), t.dropLng());
        out.put("rider", Map.of("lat", at.getY(), "lng", at.getX()));
        out.put("etaSeconds", Math.round(metres / METRES_PER_SECOND));
        return out;
    }

    /** Haversine distance in metres. */
    private static double distance(double lat1, double lng1, double lat2, double lng2) {
        double a = Math.pow(Math.sin(Math.toRadians(lat2 - lat1) / 2), 2)
            + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
            * Math.pow(Math.sin(Math.toRadians(lng2 - lng1) / 2), 2);
        return 2 * 6_371_000 * Math.asin(Math.sqrt(a));
    }
}
