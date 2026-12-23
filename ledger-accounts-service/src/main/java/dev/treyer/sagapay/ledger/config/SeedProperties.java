package dev.treyer.sagapay.ledger.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** The file the local seed reads its accounts from. */
@ConfigurationProperties(prefix = "ledger.seed")
public record SeedProperties(String manifestPath) {

    public SeedProperties {
        if (manifestPath == null || manifestPath.isBlank()) {
            throw new IllegalArgumentException(
                    "ledger.seed.manifest-path must be set: the local seed needs its manifest");
        }
    }
}
