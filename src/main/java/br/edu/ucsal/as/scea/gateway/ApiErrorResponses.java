package br.edu.ucsal.as.scea.gateway;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

/**
 * Answers a refusal of the gateway with the same JSON the services use ({@code ApiError}: status, error,
 * message, path, timestamp, fields), in Portuguese (RNF003), so the front-end shows it as before.
 */
final class ApiErrorResponses {

    static final String UNAUTHENTICATED = "Autenticação necessária. Faça login novamente.";
    static final String IDENTITY_UNAVAILABLE =
            "O serviço de autenticação está indisponível; não foi possível confirmar a sessão. Tente novamente mais tarde.";

    private static final ZoneId ZONE = ZoneId.of("America/Bahia");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private ApiErrorResponses() {
    }

    /** 401 with {@code WWW-Authenticate: Bearer}, as the resource server of the services answers. */
    static Mono<Void> unauthenticated(ServerWebExchange exchange) {
        exchange.getResponse().getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        return write(exchange, HttpStatus.UNAUTHORIZED, "Não autenticado", UNAUTHENTICATED);
    }

    static Mono<Void> identityUnavailable(ServerWebExchange exchange) {
        return write(exchange, HttpStatus.SERVICE_UNAVAILABLE, "Serviço indisponível", IDENTITY_UNAVAILABLE);
    }

    private static Mono<Void> write(ServerWebExchange exchange, HttpStatus status, String error, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", status.value());
        body.put("error", error);
        body.put("message", message);
        body.put("path", exchange.getRequest().getURI().getPath());
        body.put("timestamp", OffsetDateTime.now(ZONE).toString());
        body.put("fields", List.of());
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        DataBuffer buffer = response.bufferFactory().wrap(JSON.writeValueAsString(body).getBytes(StandardCharsets.UTF_8));
        return response.writeWith(Mono.just(buffer));
    }
}
