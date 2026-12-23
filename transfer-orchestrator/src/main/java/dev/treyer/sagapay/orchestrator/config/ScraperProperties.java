package dev.treyer.sagapay.orchestrator.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The credential the metrics scraper presents on the management port, separate from any user
 * token.
 */
@ConfigurationProperties(prefix = "scraper")
public record ScraperProperties(@DefaultValue("scraper") String username, String password) {

    public ScraperProperties {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("scraper.username must be set: the scraper needs a name");
        }
        if (password == null || password.isBlank()) {
            throw new IllegalArgumentException("scraper.password must be set: the metrics need a credential");
        }
    }
}
