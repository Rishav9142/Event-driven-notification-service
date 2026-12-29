package dev.notifyflow.config;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
class ApiSecurity {
    static final String ISSUER = "urn:notifyflow:local";

    @Bean
    SecretKey signingKey(@Value("${notifyflow.jwt-secret}") String secret) {
        if (!secret.matches("[a-f0-9]{64}")) throw new IllegalStateException("Run scripts/setup.py");
        return new SecretKeySpec(java.util.HexFormat.of().parseHex(secret), "HmacSHA256");
    }

    @Bean
    JwtDecoder decoder(SecretKey key) {
        var decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(ISSUER));
        return decoder;
    }

    @Bean
    SecurityFilterChain access(HttpSecurity http, @Value("${notifyflow.metrics-key}") String metricsKey)
            throws Exception {
        if (metricsKey.length() < 32) throw new IllegalStateException("Regenerate METRICS_KEY");
        var roles = new JwtGrantedAuthoritiesConverter();
        roles.setAuthoritiesClaimName("role");
        roles.setAuthorityPrefix("ROLE_");
        var authentication = new JwtAuthenticationConverter();
        authentication.setJwtGrantedAuthoritiesConverter(roles);
        // No authentication cookies. HTTP clients explicitly attach credentials.
        return http.csrf(c -> c.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .oauth2ResourceServer(o -> o.jwt(j -> j.jwtAuthenticationConverter(authentication)))
                .authorizeHttpRequests(a -> a
                        .requestMatchers("/", "/index.html", "/app.js", "/style.css", "/favicon.svg",
                                "/actuator/health", "/error", "/v1/auth/token", "/ws/inbox").permitAll()
                        .requestMatchers("/actuator/prometheus").access((auth, context) -> {
                            String supplied = context.getRequest().getHeader("X-Metrics-Key");
                            return new AuthorizationDecision(supplied != null && MessageDigest.isEqual(
                                    supplied.getBytes(StandardCharsets.UTF_8), metricsKey.getBytes(StandardCharsets.UTF_8)));
                        })
                        .requestMatchers("/v1/me/**").hasRole("RECIPIENT")
                        .requestMatchers("/v1/admin/**").hasRole("OPERATOR")
                        .requestMatchers("/v1/events").hasRole("PRODUCER")
                        .requestMatchers("/v1/events/*").hasAnyRole("PRODUCER", "OPERATOR")
                        .anyRequest().denyAll())
                .build();
    }
}
