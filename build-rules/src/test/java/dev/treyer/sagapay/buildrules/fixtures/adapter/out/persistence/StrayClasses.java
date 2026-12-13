package dev.treyer.sagapay.buildrules.fixtures.adapter.out.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.RestController;

@RestController
class StrayController {}

interface StrayJpaRepository extends JpaRepository<String, String> {}

class AccountCleanupJob {
    @Scheduled(fixedDelay = 1)
    void expireAccounts() {}
}

class StrayListener {
    @KafkaListener(topics = "accounts")
    void onAccount(String message) {}
}
