package br.edu.ucsal.as.scea.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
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
 * The routes of the gateway (INF-02) against the {@link FakeServices}, always with a valid token (the token
 * check is in {@link TokenCheckFilterTest}). The audit-service is left out on purpose: a service that is not up.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "eureka.client.enabled=false",
        "scea.jwt.secret=" + FakeServices.SECRET,
        "spring.cloud.gateway.server.webflux.globalcors.cors-configurations.[/**].allowed-origins=http://localhost:4200"})
class GatewayRoutesTest {

    private final HttpClient http = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @DynamicPropertySource
    static void services(DynamicPropertyRegistry registry) {
        FakeServices.register(registry, FakeServices.NAMES);
    }

    @BeforeEach
    void resetCalls() {
        FakeServices.reset();
    }

    @ParameterizedTest(name = "{0} {1} → {2}")
    @CsvSource({
            "GET,    /institutions?name=puc,                     academic-service",
            "GET,    /academic-centers/1,                        academic-service",
            "POST,   /courses,                                   academic-service",
            "GET,    /shifts,                                    academic-service",
            "GET,    /professors,                                academic-service",
            "GET,    /professors/1,                              academic-service",
            "GET,    /academic-reports/structure.pdf,            academic-service",
            "POST,   /auth/login,                                identity-service",
            "PUT,    /accounts/1/roles/ADMIN,                    identity-service",
            "GET,    /spaces/catalog,                            spaces-service",
            "GET,    /spaces/1/software,                         spaces-service",
            "GET,    /computer-types,                            spaces-service",
            "POST,   /reservations,                              requests-service",
            "PATCH,  /software-requests/1/approve,               requests-service",
            "GET,    /my-requests,                               requests-service",
            "GET,    /request-reports/mine.pdf,                  requests-service",
    })
    void eachPathGoesToItsServiceIntact(String method, String path, String service) throws Exception {
        HttpResponse<String> response = send(method, path, null);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo(service + " " + method + " " + path);
    }

    /** Changes in two services go to the orchestrator (D46); the reads of the same paths stay with the service. */
    @ParameterizedTest(name = "{0} {1} → {2}")
    @CsvSource({
            "POST,   /professors,                        orchestrator",
            "PUT,    /professors/1,                      orchestrator",
            "PATCH,  /professors/1/deactivate,           orchestrator",
            "PATCH,  /software-requests/1/install,       orchestrator",
            "GET,    /professors,                        academic-service",
            "GET,    /professors/1,                      academic-service",
            "PUT,    /professors/1/other,                academic-service",
            "GET,    /software-requests/1,               requests-service",
    })
    void sagasGoToTheOrchestratorBeforeTheGenericRoutes(String method, String path, String service) throws Exception {
        assertThat(send(method, path, null).body()).isEqualTo(service + " " + method + " " + path);
    }

    /** The internal routes are for service to service calls (D47): refused here without calling anyone. */
    @ParameterizedTest
    @CsvSource({"/internal/professors/1", "/internal/accounts", "/internal"})
    void internalRoutesAreNeverPublic(String path) throws Exception {
        assertThat(send("GET", path, null).statusCode()).isEqualTo(404);
        assertThat(send("POST", path, "{}").statusCode()).isEqualTo(404);
        assertThat(FakeServices.CALLS).hasValue(0);
    }

    /** Only what is listed is public: a path of no route never reaches a service. */
    @Test
    void unknownPathGets404() throws Exception {
        assertThat(send("GET", "/actuator/gateway/routes", null).statusCode()).isEqualTo(404);
        assertThat(send("GET", "/admin-debug", null).statusCode()).isEqualTo(404);
        assertThat(FakeServices.CALLS).hasValue(0);
    }

    /** The token and the body reach the service untouched: each service still checks the token. */
    @Test
    void tokenAndBodyReachTheService() throws Exception {
        String token = FakeServices.validToken();
        HttpRequest request = HttpRequest.newBuilder(uri("/accounts/1"))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"email\":\"joao@ucsal.br\"}"))
                .build();

        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());

        assertThat(response.headers().firstValue("X-Received-Authorization")).hasValue("Bearer " + token);
        assertThat(response.headers().firstValue("X-Received-Body")).hasValue("{\"email\":\"joao@ucsal.br\"}");
    }

    /** A service that is not up (here, the audit-service) answers 503, not a hang nor a 500. */
    @Test
    void serviceNotRegisteredGets503() throws Exception {
        assertThat(send("GET", "/audit-logs", null).statusCode()).isEqualTo(503);
    }

    // ---------------------------------------------------------------- CORS (RNF011)

    @Test
    void preflightFromTheFrontEndIsAllowed() throws Exception {
        HttpResponse<String> response = preflight("http://localhost:4200", "PATCH");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Access-Control-Allow-Origin")).hasValue("http://localhost:4200");
        assertThat(response.headers().firstValue("Access-Control-Allow-Methods").orElseThrow()).contains("PATCH");
        assertThat(response.headers().firstValue("Access-Control-Max-Age")).hasValue("3600");
        assertThat(FakeServices.CALLS).hasValue(0);
    }

    @Test
    void preflightFromAnotherOriginIsRefused() throws Exception {
        HttpResponse<String> response = preflight("http://evil.example", "GET");

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.headers().firstValue("Access-Control-Allow-Origin")).isEmpty();
    }

    /** One Access-Control-Allow-Origin only, from the gateway: two would make the browser refuse the answer. */
    @Test
    void answerToTheFrontEndCarriesOneAllowOrigin() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(uri("/institutions"))
                .header("Origin", "http://localhost:4200")
                .header("Authorization", "Bearer " + FakeServices.validToken()).GET().build();

        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());

        assertThat(response.headers().allValues("Access-Control-Allow-Origin")).containsExactly("http://localhost:4200");
    }

    // ---------------------------------------------------------------- helpers

    private HttpResponse<String> preflight(String origin, String method) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(uri("/institutions"))
                .header("Origin", origin)
                .header("Access-Control-Request-Method", method)
                .header("Access-Control-Request-Headers", "authorization, content-type")
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> send(String method, String path, String body) throws Exception {
        HttpRequest.BodyPublisher publisher = body == null
                ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body);
        HttpRequest request = HttpRequest.newBuilder(uri(path)).method(method, publisher)
                .header("Authorization", "Bearer " + FakeServices.validToken()).build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }
}
