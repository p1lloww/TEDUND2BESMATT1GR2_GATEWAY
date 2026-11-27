package br.edu.ucsal.as.scea.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * With the identity-service off the air the session cannot be confirmed: 503, not 401, so the front-end does
 * not send the user to the login for a failure that is not theirs (INF-03).
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "eureka.client.enabled=false",
        "scea.jwt.secret=" + FakeServices.SECRET})
class IdentityUnavailableTest {

    @LocalServerPort
    private int port;

    @DynamicPropertySource
    static void services(DynamicPropertyRegistry registry) throws Exception {
        FakeServices.register(registry, List.of("academic-service"));
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        registry.add("spring.cloud.discovery.client.simple.instances.identity-service[0].uri",
                () -> "http://localhost:" + closedPort);
    }

    @Test
    void validTokenGets503WhenTheSessionCannotBeConfirmed() throws Exception {
        FakeServices.reset();
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/institutions"))
                .header("Authorization", "Bearer " + FakeServices.validToken()).GET().build();

        HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(response.body()).contains("O serviço de autenticação está indisponível");
        assertThat(FakeServices.CALLS).hasValue(0);
    }
}
