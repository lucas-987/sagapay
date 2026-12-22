package dev.treyer.sagapay.buildrules.fixtures.adapter.in.scheduler;

import org.springframework.scheduling.annotation.Scheduled;

class AccountExpiryJob {
    @Scheduled(fixedDelay = 1)
    void expireAccounts() {}
}

class AccountExpiry {
    @Scheduled(fixedDelay = 1)
    void expireAccounts() {}
}

class AccountSweeper {
    @Scheduled(fixedDelay = 1)
    void expireAccounts() {}
}
