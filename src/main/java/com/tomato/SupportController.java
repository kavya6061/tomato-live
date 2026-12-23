package com.tomato;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;

/** The model only chooses which tool to run; every fact in the answer is read from the database. */
@RestController
@RequestMapping("/api/support")
class SupportController {
    private static final int LATE_AFTER_MINUTES = 30;
    private static final Set<String> TOOLS = Set.of("get_order_status", "get_delay_reason");

    record Ask(Long orderId, String question) {}
    record Facts(String status, boolean paid, Long riderId, long minutes, long pendingOffers) {}

    private final JdbcClient db;
    private final OrderService orders;
    private final String apiKey;
    private final String model;
    private final RestClient http;

    SupportController(JdbcClient db, OrderService orders, @Value("${GEMINI_API_KEY:}") String apiKey,
                      @Value("${LLM_MODEL:gemini-3.8-flash}") String model) {
        this.db = db; this.orders = orders; this.apiKey = apiKey; this.model = model;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(8));
        http = RestClient.builder().requestFactory(factory).build();
    }

    @PostMapping("/ask")
    Map<String, Object> ask(@AuthenticationPrincipal Jwt user, @RequestBody Ask body) {
        if (body.question() == null || body.question().isBlank() || body.question().length() > 500)
            throw new Errors.ApiException(HttpStatus.BAD_REQUEST, "question is required (max 500 characters)");
        long orderId = body.orderId() != null ? body.orderId()
            : db.sql("SELECT id FROM orders WHERE customer_id=? ORDER BY id DESC LIMIT 1")
                .param(Long.parseLong(user.getSubject())).query(Long.class).optional()
                .orElseThrow(() -> new Errors.ApiException(HttpStatus.NOT_FOUND, "No order found"));
        orders.get(user, orderId); // only the people on this order may ask about it

        String tool = chooseWithModel(body.question());
        String router = "llm";
        if (tool.startsWith("!")) {
            router = "keywords (" + tool.substring(1) + ")";
            String q = body.question().toLowerCase();
            tool = q.matches("(?s).*(late|delay|why|slow|long).*") ? "get_delay_reason" : "get_order_status";
        }
        Facts f = facts(orderId);
        String reason = reason(f);
        String answer = "Order " + orderId + " is currently " + f.status()
            + (f.riderId() == null ? ". No rider is assigned yet." : ". Rider " + f.riderId() + " is assigned.");
        if (tool.equals("get_delay_reason"))
            answer += " " + explain(reason) + " It was placed " + f.minutes() + " minutes ago"
                + (late(f) ? ", which counts as late." : ", which is within the " + LATE_AFTER_MINUTES + " minute window.");
        return Map.of("orderId", orderId, "status", f.status(), "delayReason", reason,
                      "answer", answer, "toolCalls", List.of(tool), "router", router);
    }

    /** Delay classification for operations (admin only). */
    @GetMapping("/delays")
    List<Map<String, Object>> delays(@AuthenticationPrincipal Jwt user) {
        if (!"ADMIN".equals(user.getClaimAsString("role")))
            throw new Errors.ApiException(HttpStatus.FORBIDDEN, "Admins only");
        return db.sql("SELECT id FROM orders WHERE status NOT IN ('DELIVERED','CANCELLED') ORDER BY id LIMIT 100")
            .query(Long.class).list().stream().map(id -> {
                Facts f = facts(id);
                return Map.<String, Object>of("orderId", id, "status", f.status(),
                    "delayReason", reason(f), "late", late(f));
            }).toList();
    }

    private Facts facts(long orderId) {
        return db.sql("""
            SELECT status, paid, rider_id,
                   CAST(EXTRACT(EPOCH FROM now() - created_at) / 60 AS BIGINT) AS minutes,
                   (SELECT count(*) FROM offers WHERE order_id=orders.id AND status='PENDING') AS pending_offers
            FROM orders WHERE id=?""").param(orderId).query(Facts.class).single();
    }

    private static boolean late(Facts f) {
        return f.minutes() > LATE_AFTER_MINUTES && !f.status().equals("DELIVERED") && !f.status().equals("CANCELLED");
    }

    private static String reason(Facts f) {
        return switch (f.status()) {
            case "PLACED" -> f.paid() ? "RESTAURANT_NOT_ACCEPTED" : "PAYMENT_PENDING";
            case "ACCEPTED" -> "FOOD_PREPARING";
            case "READY" -> f.riderId() != null ? "RIDER_COMING_TO_RESTAURANT"
                : f.pendingOffers() > 0 ? "WAITING_FOR_RIDER_TO_ACCEPT" : "NO_RIDER_AVAILABLE";
            case "PICKED_UP" -> "ON_THE_WAY";
            default -> "NONE";
        };
    }

    private static String explain(String reason) {
        return switch (reason) {
            case "PAYMENT_PENDING" -> "We have not received the payment confirmation yet.";
            case "RESTAURANT_NOT_ACCEPTED" -> "The restaurant has not accepted it yet.";
            case "FOOD_PREPARING" -> "The restaurant is preparing the food.";
            case "NO_RIDER_AVAILABLE" -> "The food is ready but no rider is available yet.";
            case "WAITING_FOR_RIDER_TO_ACCEPT" -> "A rider has been offered the order and has not accepted yet.";
            case "RIDER_COMING_TO_RESTAURANT" -> "The rider still has to pick up the food.";
            case "ON_THE_WAY" -> "The food is on the way to you.";
            default -> "The order is closed, so there is no active delay.";
        };
    }

    /** Function calling. Returns "!reason" if the model cannot be used. */
    private String chooseWithModel(String question) {
        if (apiKey.isBlank()) return "!no API key";
        try {
            var request = Map.of(
                "contents", List.of(Map.of("role", "user", "parts", List.of(Map.of("text", question)))),
                "tools", List.of(Map.of("functionDeclarations", List.of(
                    Map.of("name", "get_order_status", "description", "Where the order is and its current status"),
                    Map.of("name", "get_delay_reason", "description", "Why the order is late or slow")))),
                "toolConfig", Map.of("functionCallingConfig", Map.of("mode", "ANY")));
            JsonNode res = http.post()
                .uri("https://generativelanguage.googleapis.com/v1beta/models/{m}:generateContent", model)
                .header("x-goog-api-key", apiKey).contentType(MediaType.APPLICATION_JSON)
                .body(request).retrieve().body(JsonNode.class);
            for (JsonNode part : res.path("candidates").path(0).path("content").path("parts")) {
                String name = part.path("functionCall").path("name").asText("");
                if (TOOLS.contains(name)) return name;
            }
        } catch (org.springframework.web.client.RestClientResponseException e) {
            return "!HTTP " + e.getStatusCode().value() + " from " + model;
        } catch (Exception e) {
            org.slf4j.LoggerFactory.getLogger(getClass()).warn("Model call failed: {}", e.getClass().getSimpleName());
            return "!" + e.getClass().getSimpleName();
        }
        return "!no function call in reply";
    }
}
