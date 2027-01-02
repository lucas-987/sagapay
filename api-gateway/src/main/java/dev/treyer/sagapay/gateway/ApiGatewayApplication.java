package dev.treyer.sagapay.gateway;

import dev.treyer.sagapay.common.secrets.RequiresSecrets;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
@RequiresSecrets({"scraper.password"})
public class ApiGatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(ApiGatewayApplication.class, args);
    }
}
