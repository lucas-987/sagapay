package dev.treyer.sagapay.buildrules.fixtures.adapter.in.kafka;

import org.springframework.scheduling.annotation.Scheduled;

class AccountExpiryJob {
    @Scheduled(fixedDelay = 1)
    void expireAccounts() {}
}
