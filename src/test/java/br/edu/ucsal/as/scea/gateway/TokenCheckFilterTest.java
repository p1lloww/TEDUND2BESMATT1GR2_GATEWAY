package br.edu.ucsal.as.scea.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The token check of the gateway (INF-03, D49): public routes go without token; a missing, forged, expired
 * or revoked token gets 401 and the request never reaches the service; a valid one goes on untouched.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "eureka.client.enabled=false",
        "scea.jwt.secret=" + FakeServices.SECRET})
class TokenCheckFilterTest {

    private final HttpClient http = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @DynamicPropertySource
    static void services(DynamicPropertyRegistry registry) {
        FakeServices.register(registry, FakeServices.NAMES);
    }

    @BeforeEach
    void reset() {
        FakeServices.reset();
    }

    /** As in the monolith (D09): who calls these has no token yet. */
    @ParameterizedTest
    @CsvSource({"/auth/login", "/auth/password", "/auth/password/forgot"})
    void publicRoutesGoOnWithoutToken(String path) throws Exception {
        HttpResponse<String> response = send(post(path));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo("identity-service POST " + path);
        assertThat(FakeServices.SESSION_CHECKS).hasValue(0);
    }

    /** An expired token left in the front-end does not block the login (the services do the same). */
    @Test
    void loginGoesOnEvenWithAnExpiredTokenInTheHeader() throws Exception {
        String expired = FakeServices.token(FakeServices.SECRET, "scea", Instant.now().minusSeconds(60));

        assertThat(send(post("/auth/login").header("Authorization", "Bearer " + expired)).statusCode()).isEqualTo(200);
    }

    /** Only the POST is open: the logout, also under /auth, needs the token it ends (RF003). */
    @Test
    void logoutNeedsAToken() throws Exception {
        assertThat(send(post("/auth/logout")).statusCode()).isEqualTo(401);
        assertThat(send(get("/auth/login")).statusCode()).isEqualTo(401);
        assertThat(FakeServices.CALLS).hasValue(0);
    }

    @Test
    void withoutTokenGets401InTheErrorFormatOfTheServices() throws Exception {
        HttpResponse<String> response = send(get("/institutions"));

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().firstValue("WWW-Authenticate")).hasValue("Bearer");
        assertThat(response.headers().firstValue("Content-Type").orElseThrow()).contains("application/json");
        assertThat(response.body())
                .contains("\"status\":401", "\"error\":\"Não autenticado\"",
                        "\"message\":\"Autenticação necessária. Faça login novamente.\"", "\"path\":\"/institutions\"",
                        "\"timestamp\":", "\"fields\":[]");
        assertThat(FakeServices.CALLS).hasValue(0);
    }

    @Test
    void notABearerTokenGets401() throws Exception {
        assertThat(send(get("/institutions").header("Authorization", "Token not-a-bearer-scheme")).statusCode()).isEqualTo(401);
        assertThat(send(get("/institutions").header("Authorization", "Bearer não-é-um-jwt")).statusCode()).isEqualTo(401);
        assertThat(FakeServices.CALLS).hasValue(0);
        assertThat(FakeServices.SESSION_CHECKS).hasValue(0);
    }

    /** Forged, expired or from another issuer: refused here, without asking the identity-service. */
    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "another secret,  another-secret-with-at-least-32-bytes-long, scea,  300",
            "expired,         test-secret-with-at-least-32-bytes-for-hs256, scea, -60",
            "another issuer,  test-secret-with-at-least-32-bytes-for-hs256, other, 300"})
    void invalidTokenGets401WithoutAskingTheIdentityService(String reason, String secret, String issuer, long seconds)
            throws Exception {
        String token = FakeServices.token(secret, issuer, Instant.now().plusSeconds(seconds));

        assertThat(send(get("/institutions").header("Authorization", "Bearer " + token)).statusCode()).isEqualTo(401);
        assertThat(FakeServices.SESSION_CHECKS).hasValue(0);
        assertThat(FakeServices.CALLS).hasValue(0);
    }

    /** RF003 on every route: after the logout the identity-service refuses the version and nobody gets the request. */
    @Test
    void revokedTokenGets401AndNeverReachesTheService() throws Exception {
        String token = FakeServices.validToken();
        FakeServices.REVOKED.add(token);

        HttpResponse<String> response = send(get("/institutions").header("Authorization", "Bearer " + token));

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.body()).contains("Autenticação necessária. Faça login novamente.");
        assertThat(FakeServices.SESSION_CHECKS).hasValue(1);
        assertThat(FakeServices.CALLS).hasValue(0);
    }

    @Test
    void validTokenIsCheckedOnceAndGoesOnUntouched() throws Exception {
        String token = FakeServices.validToken();

        HttpResponse<String> response = send(get("/institutions").header("Authorization", "Bearer " + token));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo("academic-service GET /institutions");
        assertThat(response.headers().firstValue("X-Received-Authorization")).hasValue("Bearer " + token);
        assertThat(FakeServices.SESSION_CHECKS).hasValue(1);
    }

    /** The CORS preflight carries no token: the browser sends it before the real request. */
    @Test
    void preflightGoesWithoutToken() throws Exception {
        HttpRequest.Builder preflight = HttpRequest.newBuilder(uri("/institutions"))
                .header("Origin", "http://localhost:4200")
                .header("Access-Control-Request-Method", "GET")
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody());

        assertThat(send(preflight).statusCode()).isEqualTo(200);
    }

    /** /internal is refused with 404 by its route (INF-02), token or not. */
    @Test
    void internalRoutesStay404() throws Exception {
        assertThat(send(get("/internal/tokens/current")).statusCode()).isEqualTo(404);
    }

    @Test
    void secretShorterThan32BytesStopsTheStartup() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> TokenCheckFilter.secretKey("curto"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SCEA_JWT_SECRET");
    }

    private HttpRequest.Builder get(String path) {
        return HttpRequest.newBuilder(uri(path)).GET();
    }

    private HttpRequest.Builder post(String path) {
        return HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{}"));
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }
}
