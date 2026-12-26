package dev.treyer.sagapay.fraud;

import dev.treyer.sagapay.common.secrets.RequiresSecrets;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@RequiresSecrets({"SAGAPAY_DB_PASSWORD", "FRAUD_APP_PASSWORD", "scraper.password"})
public class FraudDetectionServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(FraudDetectionServiceApplication.class, args);
    }
}
