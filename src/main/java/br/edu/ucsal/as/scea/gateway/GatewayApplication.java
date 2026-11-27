package br.edu.ucsal.as.scea.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * API Gateway of the SCEA (INF-02, D46, D51): the only address the front-end knows. The routes, the
 * CORS and the block of the internal routes are in {@code application.yml}.
 */
@SpringBootApplication
public class GatewayApplication {

	public static void main(String[] args) {
		SpringApplication.run(GatewayApplication.class, args);
	}

}
