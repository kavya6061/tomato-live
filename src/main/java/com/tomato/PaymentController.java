package com.tomato;

import static org.springframework.http.HttpStatus.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
class PaymentController {
    private static final Pattern HEADER = Pattern.compile("t=(\\d{1,12}),v1=([0-9a-fA-F]{64})");

    private final JdbcClient db;
    private final ObjectMapper json;
    private final byte[] secret;

    PaymentController(JdbcClient db, ObjectMapper json, @Value("${app.webhook-secret}") String secret) {
        this.db = db; this.json = json; this.secret = secret.getBytes(StandardCharsets.UTF_8);
    }

    @PostMapping("/api/payments/webhook")
    @Transactional
    Map<String, String> webhook(@RequestHeader(value = "X-Signature", required = false) String signature,
                                @RequestBody byte[] raw) throws IOException, GeneralSecurityException {
        verify(signature, raw);
        JsonNode event = json.readTree(raw);
        String id = event.path("id").asText("");
        long orderId = event.path("data").path("order_id").asLong(0);
        JsonNode amount = event.path("data").path("amount");
        require(!id.isBlank() && orderId > 0 && amount.isNumber()
            && "payment.succeeded".equals(event.path("type").asText()), BAD_REQUEST, "Invalid event");

        // Primary key makes a replayed or parallel delivery a no-op.
        if (db.sql("INSERT INTO payment_events(id) VALUES (?) ON CONFLICT DO NOTHING").param(id).update() == 0)
            return Map.of("status", "duplicate");

        BigDecimal total = db.sql("SELECT total FROM orders WHERE id=? FOR UPDATE").param(orderId)
            .query(BigDecimal.class).optional()
            .orElseThrow(() -> new Errors.ApiException(NOT_FOUND, "Order not found"));
        require(total.compareTo(amount.decimalValue()) == 0, BAD_REQUEST, "Amount mismatch");
        db.sql("UPDATE orders SET paid=true WHERE id=?").param(orderId).update();
        return Map.of("status", "processed");
    }

    private void verify(String header, byte[] raw) throws GeneralSecurityException {
        var m = header == null ? null : HEADER.matcher(header);
        require(m != null && m.matches(), UNAUTHORIZED, "Missing or bad signature");
        String t = m.group(1);
        require(Math.abs(Instant.now().getEpochSecond() - Long.parseLong(t)) <= 300, UNAUTHORIZED, "Stale timestamp");
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret, "HmacSHA256"));
        mac.update((t + ".").getBytes(StandardCharsets.UTF_8));
        // Constant-time comparison to avoid leaking the signature.
        require(MessageDigest.isEqual(mac.doFinal(raw), HexFormat.of().parseHex(m.group(2))),
            UNAUTHORIZED, "Invalid signature");
    }

    private static void require(boolean ok, HttpStatus status, String message) {
        if (!ok) throw new Errors.ApiException(status, message);
    }
}
