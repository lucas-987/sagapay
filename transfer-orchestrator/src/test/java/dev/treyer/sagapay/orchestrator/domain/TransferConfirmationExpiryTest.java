package dev.treyer.sagapay.orchestrator.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class TransferConfirmationExpiryTest {

    private static Transfer transfer(TransferStatus status, TransferFailureReason failureReason) {
        Transfer transfer = new Transfer(
                UUID.fromString("0a1b2c3d-0000-4000-8000-000000000001"),
                UUID.fromString("0a1b2c3d-0000-4000-8000-000000000002"),
                UUID.fromString("0a1b2c3d-0000-4000-8000-000000000003"),
                UUID.fromString("0a1b2c3d-0000-4000-8000-000000000004"),
                UUID.fromString("0a1b2c3d-0000-4000-8000-000000000005"),
                UUID.fromString("0a1b2c3d-0000-4000-8000-000000000006"),
                new BigDecimal("25.0000"),
                "EUR",
                null,
                Instant.parse("2026-12-01T10:00:00Z"));
        ReflectionTestUtils.setField(transfer, "status", status);
        ReflectionTestUtils.setField(transfer, "failureReason", failureReason);
        return transfer;
    }

    @Test
    void aTransferFailedForAnExpiredConfirmationSaysSo() {
        assertThat(transfer(TransferStatus.FAILED, TransferFailureReason.VERIFICATION_EXPIRED)
                        .hasFailedForExpiredConfirmation())
                .isTrue();
    }

    @ParameterizedTest
    @EnumSource(value = TransferFailureReason.class, names = "VERIFICATION_EXPIRED", mode = EnumSource.Mode.EXCLUDE)
    void aTransferFailedForAnotherReasonDoesNot(TransferFailureReason failureReason) {
        assertThat(transfer(TransferStatus.FAILED, failureReason).hasFailedForExpiredConfirmation())
                .isFalse();
    }

    @Test
    void aFailedTransferWithoutReasonDoesNot() {
        assertThat(transfer(TransferStatus.FAILED, null).hasFailedForExpiredConfirmation())
                .isFalse();
    }

    @ParameterizedTest
    @EnumSource(value = TransferStatus.class, names = "FAILED", mode = EnumSource.Mode.EXCLUDE)
    void aTransferThatDidNotFailDoesNot(TransferStatus status) {
        assertThat(transfer(status, TransferFailureReason.VERIFICATION_EXPIRED).hasFailedForExpiredConfirmation())
                .isFalse();
    }
}
