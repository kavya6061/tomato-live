package com.tomato;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/riders/{id}")
class RiderController {
    record Location(@NotNull @Min(-85) @Max(85) Double lat, @NotNull @Min(-180) @Max(180) Double lng) {}

    private final JdbcClient db;
    private final StringRedisTemplate redis;

    RiderController(JdbcClient db, StringRedisTemplate redis) { this.db = db; this.redis = redis; }

    @PostMapping("/location")
    void location(@AuthenticationPrincipal Jwt user, @PathVariable("id") long id, @Valid @RequestBody Location at) {
        requireSelf(user, id);
        redis.opsForGeo().add("riders:geo", new Point(at.lng(), at.lat()), String.valueOf(id));
        redis.opsForZSet().add("riders:seen", String.valueOf(id), System.currentTimeMillis());
    }

    @GetMapping("/offers")
    Map<String, Object> offers(@AuthenticationPrincipal Jwt user, @PathVariable("id") long id) {
        requireSelf(user, id);
        List<Map<String, Object>> list = db.sql("""
            SELECT id AS offer_id, order_id FROM offers
            WHERE rider_id=? AND status='PENDING' AND expires_at > now()""")
            .param(id).query().listOfRows();
        return Map.of("offers", list);
    }

    @PostMapping("/offers/{offerId}/accept")
    @Transactional
    Map<String, Object> accept(@AuthenticationPrincipal Jwt user, @PathVariable("id") long id,
                               @PathVariable("offerId") long offerId) {
        requireSelf(user, id);
        // Atomic: a late or repeated accept matches no row.
        long orderId = db.sql("""
            UPDATE offers SET status='ACCEPTED'
            WHERE id=? AND rider_id=? AND status='PENDING' AND expires_at > now() RETURNING order_id""")
            .params(offerId, id).query(Long.class).optional()
            .orElseThrow(() -> new Errors.ApiException(HttpStatus.CONFLICT, "Offer expired or not available"));
        int rows = db.sql("UPDATE orders SET rider_id=? WHERE id=? AND status='READY' AND rider_id IS NULL")
            .params(id, orderId).update();
        if (rows != 1) throw new Errors.ApiException(HttpStatus.CONFLICT, "Order no longer available");
        return Map.of("offer_id", offerId, "order_id", orderId);
    }

    private static void requireSelf(Jwt user, long id) {
        if (!"RIDER".equals(user.getClaimAsString("role")) || !user.getSubject().equals(String.valueOf(id)))
            throw new Errors.ApiException(HttpStatus.FORBIDDEN, "Not your rider account");
    }
}
