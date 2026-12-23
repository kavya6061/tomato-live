package com.tomato;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
class AuthController {
    record Signup(@Email @NotBlank String email, @NotNull @Size(min = 8, max = 72) String password,
                  @NotNull @Pattern(regexp = "CUSTOMER|RESTAURANT|RIDER") String role) {}
    record Login(@NotBlank String email, @NotBlank String password) {}
    record User(Long id, String passwordHash, String role) {}

    private final JdbcClient db;
    private final BCryptPasswordEncoder passwords;
    private final JwtEncoder jwt;

    AuthController(JdbcClient db, BCryptPasswordEncoder passwords, JwtEncoder jwt) {
        this.db = db; this.passwords = passwords; this.jwt = jwt;
    }

    @PostMapping("/signup")
    @ResponseStatus(HttpStatus.CREATED)
    Map<String, Object> signup(@Valid @RequestBody Signup r) {
        Long id = db.sql("INSERT INTO users(email,password_hash,role) VALUES (?,?,?) RETURNING id")
            .params(r.email(), passwords.encode(r.password()), r.role()).query(Long.class).single();
        return Map.of("id", id);
    }

    @PostMapping("/login")
    Map<String, String> login(@Valid @RequestBody Login r) {
        User u = db.sql("SELECT id,password_hash,role FROM users WHERE email=?").param(r.email())
            .query(User.class).optional()
            .filter(x -> passwords.matches(r.password(), x.passwordHash()))
            .orElseThrow(() -> new Errors.ApiException(HttpStatus.UNAUTHORIZED, "Bad credentials"));
        var claims = JwtClaimsSet.builder().subject(u.id().toString()).claim("role", u.role())
            .expiresAt(Instant.now().plusSeconds(86400)).build();
        var header = JwsHeader.with(MacAlgorithm.HS256).build();
        return Map.of("token", jwt.encode(JwtEncoderParameters.from(header, claims)).getTokenValue());
    }
}
