package dev.treyer.sagapay.ledger;

import dev.treyer.sagapay.common.secrets.RequiresSecrets;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@EnableScheduling
@SpringBootApplication
@RequiresSecrets({"SAGAPAY_DB_PASSWORD", "LEDGER_APP_PASSWORD", "scraper.password"})
public class LedgerAccountsServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(LedgerAccountsServiceApplication.class, args);
    }
}
