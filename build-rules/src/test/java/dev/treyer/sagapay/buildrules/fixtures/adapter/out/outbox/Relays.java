package dev.treyer.sagapay.buildrules.fixtures.adapter.out.outbox;

import org.springframework.scheduling.annotation.Scheduled;

class AccountRelayJob {
    @Scheduled(fixedDelay = 1)
    void relayAccounts() {}
}

class AccountRelay {
    @Scheduled(fixedDelay = 1)
    void relayAccounts() {}
}
