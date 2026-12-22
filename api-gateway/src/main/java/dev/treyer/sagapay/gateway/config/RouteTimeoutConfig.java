package dev.treyer.sagapay.gateway.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Binds the route timeouts at startup, so that one that cannot work refuses the start. */
@Configuration
@EnableConfigurationProperties(RouteTimeoutProperties.class)
class RouteTimeoutConfig {}
