package dev.treyer.sagapay.buildrules.fixtures.adapter.in.kafka;

import org.springframework.kafka.annotation.KafkaListener;

class AccountListener {
    @KafkaListener(topics = "accounts")
    void onAccount(String message) {}
}

class AccountConsumer {
    @KafkaListener(topics = "accounts")
    void onAccount(String message) {}
}
