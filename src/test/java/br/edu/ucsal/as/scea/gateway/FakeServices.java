package br.edu.ucsal.as.scea.gateway;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;

/**
 * Fake services for the gateway tests: each is a small HTTP server that answers "<name> <method> <path>"
 * and echoes the token and the body in headers. The fake identity-service also answers the session route
 * of the IDA-03: 200, or 401 for a token marked as revoked. The addresses go to the fixed discovery list
 * ({@code spring.cloud.discovery.client.simple}), so the {@code lb://} routes resolve as with the Eureka.
 */
final class FakeServices {

    static final String SECRET = "test-secret-with-at-least-32-bytes-for-hs256";
    static final List<String> NAMES =
            List.of("academic-service", "identity-service", "spaces-service", "requests-service", "orchestrator");

    /** Calls that reached a service, not counting the session checks of the gateway. */
    static final AtomicInteger CALLS = new AtomicInteger();
    /** Session checks the gateway asked the identity-service (IDA-03). */
    static final AtomicInteger SESSION_CHECKS = new AtomicInteger();
    /** Tokens the fake identity-service answers as revoked (logout, profile taken away, account inactive). */
    static final Set<String> REVOKED = ConcurrentHashMap.newKeySet();

    private static final Map<String, HttpServer> SERVERS = new ConcurrentHashMap<>();

    private FakeServices() {
    }

    static void register(DynamicPropertyRegistry registry, List<String> names) {
        for (String name : names) {
            HttpServer server = SERVERS.computeIfAbsent(name, FakeServices::start);
            registry.add("spring.cloud.discovery.client.simple.instances." + name + "[0].uri",
                    () -> "http://localhost:" + server.getAddress().getPort());
        }
    }

    static void reset() {
        CALLS.set(0);
        SESSION_CHECKS.set(0);
        REVOKED.clear();
    }

    /** A token as the identity-service issues it: HS256, issuer "scea". */
    static String token(String secret, String issuer, Instant expiresAt) {
        NimbusJwtEncoder encoder = NimbusJwtEncoder
                .withSecretKey(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256")).build();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .subject(UUID.randomUUID().toString())
                .issuedAt(expiresAt.minusSeconds(600))
                .expiresAt(expiresAt)
                .claim("roles", List.of("ADMIN"))
                .claim("ver", 0)
                .build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }

    static String validToken() {
        return token(SECRET, "scea", Instant.now().plusSeconds(300));
    }

    private static HttpServer start(String name) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/", exchange -> {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                String auth = exchange.getRequestHeaders().getFirst("Authorization");
                int status = 200;
                String answer;
                if (name.equals("identity-service") && exchange.getRequestURI().getPath().equals("/internal/tokens/current")) {
                    SESSION_CHECKS.incrementAndGet();
                    boolean revoked = auth != null && REVOKED.contains(auth.substring("Bearer ".length()));
                    status = revoked ? 401 : 200;
                    answer = revoked ? "" : "{\"active\":true}";
                } else {
                    CALLS.incrementAndGet();
                    answer = name + " " + exchange.getRequestMethod() + " " + exchange.getRequestURI();
                }
                exchange.getResponseHeaders().add("X-Received-Authorization", auth == null ? "" : auth);
                exchange.getResponseHeaders().add("X-Received-Body", body);
                byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
                if (bytes.length > 0) {
                    exchange.getResponseBody().write(bytes);
                }
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
