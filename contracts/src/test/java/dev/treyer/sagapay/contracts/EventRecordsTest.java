package dev.treyer.sagapay.contracts;

import dev.treyer.sagapay.fraud.v1.ScreeningRule;
import dev.treyer.sagapay.fraud.v1.TransferCleared;
import dev.treyer.sagapay.fraud.v1.TransferFlagged;
import dev.treyer.sagapay.transfer.v1.FailureReason;
import dev.treyer.sagapay.transfer.v1.FundsReserved;
import dev.treyer.sagapay.transfer.v1.TransferBlocked;
import dev.treyer.sagapay.transfer.v1.TransferFailed;
import dev.treyer.sagapay.transfer.v1.TransferInitiated;
import dev.treyer.sagapay.transfer.v1.TransferPosted;
import org.apache.avro.io.BinaryDecoder;
import org.apache.avro.io.BinaryEncoder;
import org.apache.avro.io.DecoderFactory;
import org.apache.avro.io.EncoderFactory;
import org.apache.avro.specific.SpecificDatumReader;
import org.apache.avro.specific.SpecificDatumWriter;
import org.apache.avro.specific.SpecificRecordBase;
import org.apache.avro.util.ClassSecurityValidator;
import org.apache.avro.util.ClassSecurityValidator.ClassSecurityPredicate;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class EventRecordsTest {

    private static final UUID TRANSFER = UUID.fromString("0b8c5c52-2f55-4d4e-9a53-6a0f0c1f7d11");
    private static final UUID SENDER = UUID.fromString("7a1d3c9e-58a4-4f43-b7a4-2f2f9b1f4a22");
    private static final UUID RECIPIENT = UUID.fromString("c4e8a1b7-9d0e-4c61-8f0a-5b3d6e2c9a33");
    // The finest instant the timestamp fields hold, so that a lost digit shows.
    private static final Instant MICROSECOND_INSTANT = Instant.parse("2026-12-25T10:15:30.123456Z");

    private static ClassSecurityPredicate trustedByDefault;

    // Avro only builds a class the application declares trusted, so every reader of these events has to.
    @BeforeAll
    static void trustTheGeneratedClasses() {
        trustedByDefault = ClassSecurityValidator.getGlobal();
        ClassSecurityValidator.setGlobal(ClassSecurityValidator.composite(
                trustedByDefault,
                ClassSecurityValidator.builder()
                        .add(TransferInitiated.class)
                        .add(FundsReserved.class)
                        .add(TransferPosted.class)
                        .add(TransferBlocked.class)
                        .add(TransferFailed.class)
                        .add(TransferCleared.class)
                        .add(TransferFlagged.class)
                        .add(FailureReason.class)
                        .add(ScreeningRule.class)
                        .build()));
    }

    @AfterAll
    static void restoreTheDefaultTrust() {
        ClassSecurityValidator.setGlobal(trustedByDefault);
    }

    static Stream<Arguments> records() {
        return Stream.of(
                record("TransferInitiated", transferInitiated()),
                record("FundsReserved", fundsReserved()),
                record("TransferPosted", transferPosted()),
                record("TransferBlocked with its confirmation deadline", transferBlocked(MICROSECOND_INSTANT)),
                record("TransferBlocked without a confirmation deadline", transferBlocked(null)),
                record("TransferFailed with its reason", transferFailed(FailureReason.INSUFFICIENT_FUNDS)),
                record("TransferFailed without a reason", transferFailed(null)),
                record("TransferCleared with no reason", transferCleared(List.of())),
                record(
                        "TransferFlagged with every reason",
                        transferFlagged(List.of(
                                ScreeningRule.VELOCITY, ScreeningRule.NEW_RECIPIENT, ScreeningRule.AMOUNT_ROUND))));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("records")
    void decodesTheRecordItEncoded(SpecificRecordBase record) throws IOException {
        assertThat(decode(encode(record), record)).isEqualTo(record);
    }

    private static Arguments record(String name, SpecificRecordBase record) {
        return Arguments.of(Named.of(name, record));
    }

    private static byte[] encode(SpecificRecordBase record) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        BinaryEncoder encoder = EncoderFactory.get().binaryEncoder(bytes, null);
        new SpecificDatumWriter<SpecificRecordBase>(record.getSchema(), record.getSpecificData())
                .write(record, encoder);
        encoder.flush();
        return bytes.toByteArray();
    }

    private static SpecificRecordBase decode(byte[] bytes, SpecificRecordBase written) throws IOException {
        BinaryDecoder decoder = DecoderFactory.get().binaryDecoder(bytes, null);
        return new SpecificDatumReader<SpecificRecordBase>(
                        written.getSchema(), written.getSchema(), written.getSpecificData())
                .read(null, decoder);
    }

    private static TransferInitiated transferInitiated() {
        return TransferInitiated.newBuilder()
                .setTransferId(TRANSFER)
                .setSenderId(SENDER)
                .setRecipientId(RECIPIENT)
                .setAmount("25.00")
                .setCurrency("EUR")
                .build();
    }

    private static FundsReserved fundsReserved() {
        return FundsReserved.newBuilder()
                .setTransferId(TRANSFER)
                .setSenderId(SENDER)
                .setRecipientId(RECIPIENT)
                .setAmount("9999999999999999.9999")
                .setCurrency("CLF")
                .build();
    }

    private static TransferPosted transferPosted() {
        return TransferPosted.newBuilder()
                .setTransferId(TRANSFER)
                .setSenderId(SENDER)
                .setRecipientId(RECIPIENT)
                .setAmount("500")
                .setCurrency("JPY")
                .build();
    }

    private static TransferBlocked transferBlocked(Instant confirmationDeadline) {
        return TransferBlocked.newBuilder()
                .setTransferId(TRANSFER)
                .setSenderId(SENDER)
                .setRecipientId(RECIPIENT)
                .setAmount("80.00")
                .setCurrency("EUR")
                .setConfirmationDeadline(confirmationDeadline)
                .build();
    }

    private static TransferFailed transferFailed(FailureReason reason) {
        return TransferFailed.newBuilder()
                .setTransferId(TRANSFER)
                .setSenderId(SENDER)
                .setRecipientId(RECIPIENT)
                .setAmount("80.00")
                .setCurrency("EUR")
                .setReason(reason)
                .build();
    }

    private static TransferCleared transferCleared(List<ScreeningRule> reasons) {
        return TransferCleared.newBuilder()
                .setTransferId(TRANSFER)
                .setSenderId(SENDER)
                .setScore(0.0)
                .setReasons(reasons)
                .setModelVersion("rules-v1")
                .setTs(MICROSECOND_INSTANT)
                .build();
    }

    private static TransferFlagged transferFlagged(List<ScreeningRule> reasons) {
        return TransferFlagged.newBuilder()
                .setTransferId(TRANSFER)
                .setSenderId(SENDER)
                .setScore(0.7)
                .setReasons(reasons)
                .setModelVersion("rules-v1")
                .setTs(MICROSECOND_INSTANT)
                .build();
    }
}
