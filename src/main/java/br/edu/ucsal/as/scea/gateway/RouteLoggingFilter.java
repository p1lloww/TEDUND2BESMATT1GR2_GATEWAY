package br.edu.ucsal.as.scea.gateway;

import java.net.URI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.filter.ReactiveLoadBalancerClientFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Logs which route matched and the real address the Eureka resolved, e.g.
 * {@code GET /institutions ──route 'academic' (lb://academic-service)──▶ http://localhost:8081/institutions}.
 * Only the method and the path: never the headers, which carry the token.
 */
@Component
class RouteLoggingFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(RouteLoggingFilter.class);

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        URI target = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_REQUEST_URL_ATTR);
        if (route != null) {
            log.info("{} {} ──route '{}' ({})──▶ {}", exchange.getRequest().getMethod(),
                    exchange.getRequest().getURI().getPath(), route.getId(), route.getUri(), target);
        }
        return chain.filter(exchange);
    }

    /** Right after the filter that swaps "lb://name" for the real address. */
    @Override
    public int getOrder() {
        return ReactiveLoadBalancerClientFilter.LOAD_BALANCER_CLIENT_FILTER_ORDER + 1;
    }
}
