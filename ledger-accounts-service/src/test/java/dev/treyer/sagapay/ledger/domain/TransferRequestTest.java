package dev.treyer.sagapay.ledger.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class TransferRequestTest {

    private static final UUID FROM = UUID.fromString("00000000-0000-4000-a000-000000000001");
    private static final UUID TO = UUID.fromString("00000000-0000-4000-a000-000000000002");
    private static final UUID OTHER = UUID.fromString("00000000-0000-4000-a000-000000000009");

    private static final TransferRequest RECORDED = new TransferRequest(FROM, TO, new BigDecimal("30.0000"));

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', textBlock = """
            the same request          | 1 | 2 | 30.0000 | true
            the same amount, rescaled | 1 | 2 | 30      | true
            another sender            | 9 | 2 | 30.0000 | false
            another recipient         | 1 | 9 | 30.0000 | false
            another amount            | 1 | 2 | 30.0001 | false
            """)
    void isTheSameRequestOnlyWithTheSameAccountsAndAmount(
            String request, int from, int to, BigDecimal amount, boolean same) {
        assertThat(new TransferRequest(account(from), account(to), amount).isSameRequest(RECORDED))
                .isEqualTo(same);
    }

    @Test
    void isNotTheSameRequestAsARecordWithoutARecipient() {
        TransferRequest withoutRecipient = new TransferRequest(FROM, null, new BigDecimal("30.0000"));

        assertThat(RECORDED.isSameRequest(withoutRecipient)).isFalse();
        assertThat(withoutRecipient.isSameRequest(RECORDED)).isFalse();
    }

    private static UUID account(int number) {
        return switch (number) {
            case 1 -> FROM;
            case 2 -> TO;
            default -> OTHER;
        };
    }
}
