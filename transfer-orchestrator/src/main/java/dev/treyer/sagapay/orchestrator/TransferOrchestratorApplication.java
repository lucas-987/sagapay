package dev.treyer.sagapay.orchestrator;

import dev.treyer.sagapay.common.secrets.RequiresSecrets;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@RequiresSecrets({
    "ORCHESTRATOR_DB_PASSWORD",
    "ORCHESTRATOR_APP_PASSWORD",
    "SAGAPAY_FRAUD_VERIFICATION_CODE",
    "scraper.password"
})
public class TransferOrchestratorApplication {

    public static void main(String[] args) {
        SpringApplication.run(TransferOrchestratorApplication.class, args);
    }
}
