package dev.treyer.sagapay.orchestrator.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class SenderOnlyDetailsTest {

    private static final UUID SENDER = UUID.fromString("33333333-3333-4333-8333-333333333333");
    private static final UUID RECIPIENT = UUID.fromString("44444444-4444-4444-8444-444444444444");

    @Test
    @DisplayName("The sender is shown what only the sender is shown")
    void theSenderIsShownTheDetails() {
        assertThat(SenderOnlyDetails.isVisibleTo(SENDER, SENDER)).isTrue();
    }

    @Test
    @DisplayName("Anyone but the sender is shown none of it")
    void anyoneButTheSenderIsShownNothing() {
        assertThat(SenderOnlyDetails.isVisibleTo(SENDER, RECIPIENT)).isFalse();
    }
}
