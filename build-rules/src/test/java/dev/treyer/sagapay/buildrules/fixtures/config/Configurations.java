package dev.treyer.sagapay.buildrules.fixtures.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
class AccountConfig {}

@Configuration
class AccountWiring {}

@ConfigurationProperties("account")
record AccountProperties(long ttlMs) {
    AccountSettings toSettings() {
        return new AccountSettings();
    }
}

@ConfigurationProperties("posting")
record PostingSettings(long ttlMs) {}

record AccountSettings() {}
