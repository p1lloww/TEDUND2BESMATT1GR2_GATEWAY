package br.edu.ucsal.as.scea.gateway;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.loadbalancer.reactive.ReactorLoadBalancerExchangeFilterFunction;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Checks the login token before any request reaches a service (INF-03, D09, D49):
 *
 * <pre>
 * request ──▶ public route (login, password by the e-mail link, forgot password)? ──▶ goes on, no token
 *         ──▶ no "Authorization: Bearer"? ──▶ 401
 *         ──▶ signature HS256, expiration and issuer "scea", here with SCEA_JWT_SECRET ── fails ──▶ 401
 *         ──▶ GET lb://identity-service/internal/tokens/current with the same token (IDA-03)
 *               ├─ 401: revoked (logout, profile taken away, account inactive) ──▶ 401
 *               ├─ identity off the air or error ──▶ 503 (the session cannot be confirmed)
 *               └─ 200 ──▶ goes on to the service, with the Authorization header untouched
 * </pre>
 *
 * <p>The forged or expired token stops here, without a call to the identity-service: only the version,
 * which lives in its database, needs it. No cache of the answer: the logout holds from the next request.
 * The services keep checking the signature on their own.
 */
@Component
class TokenCheckFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(TokenCheckFilter.class);

    static final String ISSUER = "scea";
    static final String SESSION_ROUTE = "http://identity-service/internal/tokens/current";
    private static final int MIN_SECRET_BYTES = 32;
    private static final Duration IDENTITY_TIMEOUT = Duration.ofSeconds(3);
    private static final String BEARER = "Bearer ";

    /** Called by whoever has no token yet, as in the monolith (D09, D25): login and the password links. */
    private static final Set<String> PUBLIC_POSTS = Set.of("/auth/login", "/auth/password", "/auth/password/forgot");

    private enum Session { VALID, REVOKED, UNAVAILABLE }

    private final ReactiveJwtDecoder decoder;
    private final WebClient identity;

    TokenCheckFilter(@Value("${scea.jwt.secret:}") String secret, ReactorLoadBalancerExchangeFilterFunction loadBalancer) {
        NimbusReactiveJwtDecoder nimbus = NimbusReactiveJwtDecoder.withSecretKey(secretKey(secret))
                .macAlgorithm(MacAlgorithm.HS256).build();
        nimbus.setJwtValidator(JwtValidators.createDefaultWithIssuer(ISSUER));
        this.decoder = nimbus;
        // lb:// through the Eureka: "identity-service" is the name of the service, not of a machine.
        this.identity = WebClient.builder().filter(loadBalancer).build();
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        if (isPublic(request)) {
            return chain.filter(exchange);
        }
        String authorization = request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
        if (authorization == null || !authorization.startsWith(BEARER)) {
            return ApiErrorResponses.unauthenticated(exchange);
        }
        return decoder.decode(authorization.substring(BEARER.length()))
                .then(session(authorization))
                .onErrorResume(JwtException.class, invalid -> Mono.just(Session.REVOKED))
                .flatMap(session -> switch (session) {
                    case VALID -> chain.filter(exchange);
                    case REVOKED -> ApiErrorResponses.unauthenticated(exchange);
                    case UNAVAILABLE -> ApiErrorResponses.identityUnavailable(exchange);
                });
    }

    /** Before the routing to the service, so a refused request never leaves the gateway. */
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    /**
     * The open routes of the monolith, the CORS preflight (answered before the routes) and {@code /internal/**},
     * which the gateway refuses with 404 anyway (INF-02).
     */
    private static boolean isPublic(ServerHttpRequest request) {
        String path = request.getURI().getPath();
        return HttpMethod.OPTIONS.equals(request.getMethod())
                || (HttpMethod.POST.equals(request.getMethod()) && PUBLIC_POSTS.contains(path))
                || path.equals("/internal") || path.startsWith("/internal/");
    }

    private Mono<Session> session(String authorization) {
        return identity.get().uri(SESSION_ROUTE)
                .header(HttpHeaders.AUTHORIZATION, authorization)
                .exchangeToMono(answer -> answer.releaseBody().thenReturn(answer.statusCode()))
                .map(status -> status.is2xxSuccessful() ? Session.VALID
                        : status.isSameCodeAs(HttpStatus.UNAUTHORIZED) ? Session.REVOKED : Session.UNAVAILABLE)
                .timeout(IDENTITY_TIMEOUT)
                .onErrorResume(error -> {
                    log.warn("Session not confirmed by the identity-service: {}", error.toString());
                    return Mono.just(Session.UNAVAILABLE);
                });
    }

    /**
     * Stops the startup with a clear message when the secret is missing or too short, as the services do:
     * a weak key would let anyone forge a token, a different one would refuse every token.
     */
    static SecretKey secretKey(String secret) {
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("SCEA_JWT_SECRET must have at least " + MIN_SECRET_BYTES
                    + " bytes and be the same in every service (copy it from the .env.example)");
        }
        return new SecretKeySpec(bytes, "HmacSHA256");
    }
}
