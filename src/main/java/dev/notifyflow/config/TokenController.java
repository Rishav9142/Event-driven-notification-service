package dev.notifyflow.config;

import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.*;
import javax.crypto.SecretKey;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
class TokenController {
    private record Account(String subject, String role) {}
    private final Map<String, Account> clients;
    private final SecretKey key;

    TokenController(SecretKey key, @Value("${notifyflow.producer-token}") String producer,
            @Value("${notifyflow.recipient-token}") String recipient,
            @Value("${notifyflow.second-token}") String second,
            @Value("${notifyflow.operator-token}") String operator) {
        this.key = key;
        clients = Map.of(producer, new Account("taskboard", "PRODUCER"),
                recipient, new Account("user-42", "RECIPIENT"),
                second, new Account("user-43", "RECIPIENT"),
                operator, new Account("operator", "OPERATOR"));
        if (clients.keySet().stream().anyMatch(k -> !k.matches("[a-zA-Z0-9_-]{32,128}"))) {
            throw new IllegalArgumentException("Generate distinct demo keys with scripts/setup.py");
        }
    }

    @PostMapping("/v1/auth/token")
    ResponseEntity<?> issue(@RequestHeader(value = "X-Client-Key", defaultValue = "") String supplied)
            throws JOSEException {
        var account = clients.get(supplied);
        if (account == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid client key");
        var now = Instant.now();
        var claims = new JWTClaimsSet.Builder().issuer(ApiSecurity.ISSUER).subject(account.subject())
                .claim("role", account.role()).jwtID(UUID.randomUUID().toString())
                .issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(900))).build();
        var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        jwt.sign(new MACSigner(key));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of(
                "accessToken", jwt.serialize(), "expiresIn", 900, "role", account.role(),
                "subject", account.subject()));
    }
}
