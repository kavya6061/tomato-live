package com.tomato;

import org.springframework.context.annotation.Configuration;
import org.springframework.data.geo.*;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoSearchCommandArgs;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration
@EnableScheduling
class Dispatcher {
    record Pickup(Double lat, Double lng) {}

    private final JdbcClient db;
    private final StringRedisTemplate redis;
    private final TransactionTemplate tx;

    Dispatcher(JdbcClient db, StringRedisTemplate redis, TransactionTemplate tx) {
        this.db = db; this.redis = redis; this.tx = tx;
    }

    @Scheduled(fixedDelay = 1000)
    void run() {
        for (int i = 0; i < 100; i++)
            if (!Boolean.TRUE.equals(tx.execute(s -> next()))) return;
    }

    /** Handles one due job. Returns false when nothing is due. */
    private boolean next() {
        Long orderId = db.sql("SELECT order_id FROM jobs WHERE run_at <= now() ORDER BY run_at LIMIT 1 FOR UPDATE SKIP LOCKED")
            .query(Long.class).optional().orElse(null);
        if (orderId == null) return false;

        // Lock the order so it cannot be cancelled while we offer it.
        var locked = db.sql("SELECT status, rider_id FROM orders WHERE id=? FOR UPDATE SKIP LOCKED")
            .param(orderId).query().listOfRows();
        if (locked.isEmpty()) { later(orderId, 1); return true; }
        if (!"READY".equals(locked.get(0).get("status")) || locked.get(0).get("rider_id") != null) {
            db.sql("DELETE FROM jobs WHERE order_id=?").param(orderId).update();
            return true;
        }

        // Expire a timed-out offer and free that rider's slot.
        db.sql("""
            WITH x AS (UPDATE offers SET status='EXPIRED'
              WHERE order_id=? AND status='PENDING' AND expires_at <= now() RETURNING rider_id)
            UPDATE users SET load=load-1 WHERE id IN (SELECT rider_id FROM x)""").param(orderId).update();
        if (db.sql("SELECT count(*) FROM offers WHERE order_id=? AND status='PENDING'")
                .param(orderId).query(Integer.class).single() > 0) { later(orderId, 2); return true; }

        Pickup p = db.sql("""
            SELECT COALESCE(u.lat,o.lat) AS lat, COALESCE(u.lng,o.lng) AS lng
            FROM orders o JOIN users u ON u.id=o.restaurant_id WHERE o.id=?""")
            .param(orderId).query(Pickup.class).single();

        var nearby = redis.opsForGeo().search("riders:geo",
            GeoReference.fromCoordinate(p.lng(), p.lat()),
            new Distance(5, Metrics.KILOMETERS),
            GeoSearchCommandArgs.newGeoSearchArgs().sortAscending().limit(200));

        if (nearby != null) for (var result : nearby) {
            long rider = Long.parseLong(result.getContent().getName());
            if (db.sql("SELECT count(*) FROM offers WHERE order_id=? AND rider_id=? AND expires_at > now() - interval '2 minutes'")
                    .params(orderId, rider).query(Integer.class).single() > 0) continue;
            // Reserve capacity atomically; 0 rows means the rider is full.
            if (db.sql("UPDATE users SET load=load+1 WHERE id=? AND role='RIDER' AND load<capacity")
                    .param(rider).update() == 0) continue;
            db.sql("INSERT INTO offers(order_id,rider_id,expires_at) VALUES (?,?,now() + interval '30 seconds')")
                .params(orderId, rider).update();
            later(orderId, 30);
            return true;
        }
        later(orderId, 2);
        return true;
    }

    private void later(long orderId, int seconds) {
        db.sql("UPDATE jobs SET run_at = now() + make_interval(secs => ?) WHERE order_id=?")
            .params(seconds, orderId).update();
    }

    @Scheduled(fixedDelay = 5000)
    void removeSilentRiders() {
        var old = redis.opsForZSet().rangeByScore("riders:seen", 0, System.currentTimeMillis() - 60_000);
        if (old == null || old.isEmpty()) return;
        Object[] ids = old.toArray();
        redis.opsForZSet().remove("riders:geo", ids);
        redis.opsForZSet().remove("riders:seen", ids);
    }
}
