package com.tomato;

import java.time.Instant;
import java.util.*;
import java.util.stream.IntStream;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.web.bind.annotation.*;

@RestController
@ConditionalOnProperty(name = "app.eval-enabled", havingValue = "true")
class EvalController {
    record Point(double lat, double lng) {}
    record Request(int riders, int restaurants, int customers, Point near, Integer rider_capacity) {}

    private final JdbcClient db;
    private final JwtEncoder jwt;

    EvalController(JdbcClient db, JwtEncoder jwt) { this.db = db; this.jwt = jwt; }

    @PostMapping("/api/eval/actors")
    Map<String, Object> actors(@RequestBody Request r) {
        int capacity = r.rider_capacity() == null ? 2 : r.rider_capacity();
        return Map.of(
            "riders", create("RIDER", r.riders(), capacity, null),
            "restaurants", create("RESTAURANT", r.restaurants(), capacity, r.near()),
            "customers", create("CUSTOMER", r.customers(), capacity, null));
    }

    private List<Map<String, Object>> create(String role, int count, int capacity, Point at) {
        return IntStream.range(0, Math.min(count, 1000)).mapToObj(i -> {
            Long id = db.sql("INSERT INTO users(email,password_hash,role,capacity,lat,lng) VALUES (?,'!',?,?,?,?) RETURNING id")
                .params(UUID.randomUUID() + "@eval.local", role, capacity,
                        at == null ? null : at.lat(), at == null ? null : at.lng())
                .query(Long.class).single();
            var claims = JwtClaimsSet.builder().subject(id.toString()).claim("role", role)
                .expiresAt(Instant.now().plusSeconds(86400)).build();
            String token = jwt.encode(JwtEncoderParameters.from(
                JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
            Map<String, Object> actor = new LinkedHashMap<>(Map.of("id", id, "token", token));
            if (role.equals("RIDER")) actor.put("capacity", capacity);
            return actor;
        }).toList();
    }
}
