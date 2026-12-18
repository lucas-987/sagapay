package dev.treyer.sagapay.ledger.adapter.in.seed;

import dev.treyer.sagapay.ledger.application.port.out.AccountStorePort;
import dev.treyer.sagapay.ledger.config.SeedManifestException;
import dev.treyer.sagapay.ledger.config.SeedProperties;
import dev.treyer.sagapay.ledger.domain.Account;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LocalAccountSeederTest {

    private static final String BALANCE_REASON =
            "openingBalance must be a decimal string with at most four decimals, zero or more";

    @TempDir
    Path directory;

    private final AccountStorePort accounts = mock(AccountStorePort.class);

    private static Map<String, Object> identity(String id, String handle, String currency, String openingBalance) {
        return Map.of(
                "id", id,
                "handle", handle,
                "displayName", "Name of " + handle,
                "currency", currency,
                "openingBalance", openingBalance,
                "login", true);
    }

    private Path manifest(Map<String, Object>... identities) throws IOException {
        Path file = directory.resolve("manifest.json");
        Files.writeString(file, JsonMapper.builder().build().writeValueAsString(Map.of("identities", identities)));
        return file;
    }

    private LocalAccountSeeder seederOf(Path manifest) {
        return new LocalAccountSeeder(accounts, new SeedProperties(manifest.toString()));
    }

    @Test
    @DisplayName("Each identity of the manifest is created with its id, handle, name, currency and opening balance")
    @SuppressWarnings("unchecked")
    void eachIdentityIsCreatedWithItsFields() throws IOException {
        when(accounts.lookupByHandle(any())).thenReturn(Optional.empty());
        when(accounts.register(any())).thenAnswer(call -> call.getArgument(0));
        Path file = manifest(
                identity("00000000-0000-4000-a000-000000000001", "alice", "EUR", "0.00"),
                identity("00000000-0000-4000-a000-000000000002", "bob", "USD", "4.50"));

        seederOf(file).run();

        ArgumentCaptor<Account> created = ArgumentCaptor.forClass(Account.class);
        verify(accounts, times(2)).register(created.capture());
        assertThat(created.getAllValues())
                .extracting(
                        account -> account.getId().toString(),
                        Account::getHandle,
                        Account::getDisplayName,
                        Account::getCurrency,
                        Account::getBalance)
                .containsExactly(
                        tuple(
                                "00000000-0000-4000-a000-000000000001",
                                "alice",
                                "Name of alice",
                                "EUR",
                                new BigDecimal("0.00")),
                        tuple(
                                "00000000-0000-4000-a000-000000000002",
                                "bob",
                                "Name of bob",
                                "USD",
                                new BigDecimal("4.50")));
    }

    @Test
    @DisplayName("An opening balance of four decimals, the most the ledger keeps, is created as written")
    @SuppressWarnings("unchecked")
    void anOpeningBalanceOfFourDecimalsIsCreatedAsWritten() throws IOException {
        when(accounts.lookupByHandle(any())).thenReturn(Optional.empty());
        when(accounts.register(any())).thenAnswer(call -> call.getArgument(0));
        Path file = manifest(identity("00000000-0000-4000-a000-000000000001", "alice", "EUR", "1.2345"));

        seederOf(file).run();

        ArgumentCaptor<Account> created = ArgumentCaptor.forClass(Account.class);
        verify(accounts).register(created.capture());
        assertThat(created.getValue().getBalance()).isEqualTo(new BigDecimal("1.2345"));
    }

    @Test
    @DisplayName("A handle already present is skipped and the others are created")
    @SuppressWarnings("unchecked")
    void aHandleAlreadyPresentIsSkipped() throws IOException {
        when(accounts.lookupByHandle(any())).thenReturn(Optional.empty());
        when(accounts.lookupByHandle("marco"))
                .thenReturn(Optional.of(new Account(
                        UUID.fromString("00000000-0000-4000-a000-000000000013"),
                        "marco",
                        "Marco",
                        "EUR",
                        BigDecimal.ONE)));
        when(accounts.register(any())).thenAnswer(call -> call.getArgument(0));
        Path file = manifest(
                identity("00000000-0000-4000-a000-000000000001", "alice", "EUR", "1.00"),
                identity("00000000-0000-4000-a000-000000000013", "marco", "EUR", "150000.00"));

        seederOf(file).run();

        ArgumentCaptor<Account> created = ArgumentCaptor.forClass(Account.class);
        verify(accounts, times(1)).register(created.capture());
        assertThat(created.getValue().getHandle()).isEqualTo("alice");
    }

    @Test
    @DisplayName("A handle present with another id than the manifest's stops the seed, naming the handle and both ids")
    @SuppressWarnings("unchecked")
    void aHandlePresentWithAnotherIdStopsTheSeed() throws IOException {
        when(accounts.lookupByHandle("marco"))
                .thenReturn(Optional.of(new Account(
                        UUID.fromString("00000000-0000-4000-a000-0000000000ff"),
                        "marco",
                        "Marco",
                        "EUR",
                        BigDecimal.ONE)));
        Path file = manifest(identity("00000000-0000-4000-a000-000000000013", "marco", "EUR", "1.00"));

        assertThatThrownBy(() -> seederOf(file).run())
                .isInstanceOf(SeedManifestException.class)
                .hasMessage("seed manifest " + file + ": the account marco exists with id "
                        + "00000000-0000-4000-a000-0000000000ff but the manifest gives "
                        + "00000000-0000-4000-a000-000000000013; reset the local database or fix the manifest");
        verify(accounts, never()).register(any());
    }

    @Test
    @DisplayName("A manifest that cannot be read stops the seed with its path")
    void aMissingManifestStopsTheSeedWithItsPath() {
        Path missing = directory.resolve("absent.json");

        assertThatThrownBy(() -> seederOf(missing).run())
                .isInstanceOf(SeedManifestException.class)
                .hasMessage("seed manifest " + missing + " cannot be read")
                .hasCauseInstanceOf(IOException.class);
        verify(accounts, never()).register(any());
    }

    @Test
    @DisplayName("A manifest that is not JSON stops the seed with its path")
    void aManifestThatIsNotJsonStopsTheSeedWithItsPath() throws IOException {
        Path file = directory.resolve("manifest.json");
        Files.writeString(file, "{");

        assertThatThrownBy(() -> seederOf(file).run())
                .isInstanceOf(SeedManifestException.class)
                .hasMessage("seed manifest " + file + " is not valid JSON");
        verify(accounts, never()).register(any());
    }

    @Test
    @DisplayName("A manifest without an identities list stops the seed with its path")
    void aManifestWithoutIdentitiesStopsTheSeed() throws IOException {
        Path file = directory.resolve("manifest.json");
        Files.writeString(file, "{}");

        assertThatThrownBy(() -> seederOf(file).run())
                .isInstanceOf(SeedManifestException.class)
                .hasMessage("seed manifest " + file + " must hold an \"identities\" list");
    }

    @Test
    @DisplayName("An invalid identity stops the seed before any account is created")
    @SuppressWarnings("unchecked")
    void anInvalidIdentityStopsTheSeedBeforeAnyAccountIsCreated() throws IOException {
        Path file = manifest(
                identity("00000000-0000-4000-a000-000000000001", "alice", "EUR", "1.00"),
                identity("not-a-uuid", "bob", "EUR", "1.00"));

        assertThatThrownBy(() -> seederOf(file).run())
                .isInstanceOf(SeedManifestException.class)
                .hasMessage("seed manifest " + file + ", identity 1: id must be a UUID");
        verify(accounts, never()).register(any());
        verify(accounts, never()).lookupByHandle(any());
    }

    static Stream<Arguments> invalidFields() {
        return Stream.of(
                Arguments.of("handle", "", "handle must be a non-empty string"),
                Arguments.of("handle", 3, "handle must be a non-empty string"),
                Arguments.of("displayName", "", "displayName must be a non-empty string"),
                Arguments.of("currency", "eu", "currency must be three capital letters"),
                Arguments.of("currency", "euro", "currency must be three capital letters"),
                Arguments.of("openingBalance", "-1.00", BALANCE_REASON),
                Arguments.of("openingBalance", 12, BALANCE_REASON),
                Arguments.of("openingBalance", "1.23456", BALANCE_REASON),
                Arguments.of("login", "yes", "login must be true or false"));
    }

    @ParameterizedTest(name = "{0} = {1}")
    @MethodSource("invalidFields")
    @DisplayName("Each field of an identity is checked")
    void eachFieldOfAnIdentityIsChecked(String field, Object value, String reason) throws IOException {
        Map<String, Object> identity =
                new HashMap<>(identity("00000000-0000-4000-a000-000000000001", "alice", "EUR", "1.00"));
        identity.put(field, value);
        Path file = manifest(identity);

        assertThatThrownBy(() -> seederOf(file).run())
                .isInstanceOf(SeedManifestException.class)
                .hasMessage("seed manifest " + file + ", identity 0: " + reason);
    }

    @ParameterizedTest(name = "{0} missing")
    @CsvSource(
            delimiter = '|',
            value = {
                "id|id must be a UUID",
                "handle|handle must be a non-empty string",
                "displayName|displayName must be a non-empty string",
                "currency|currency must be three capital letters",
                "openingBalance|" + BALANCE_REASON,
                "login|login must be true or false"
            })
    @DisplayName("An identity with a missing field is refused like an invalid one")
    void anIdentityWithAMissingFieldIsRefused(String field, String reason) throws IOException {
        Map<String, Object> identity =
                new HashMap<>(identity("00000000-0000-4000-a000-000000000001", "alice", "EUR", "1.00"));
        identity.remove(field);
        Path file = manifest(identity);

        assertThatThrownBy(() -> seederOf(file).run())
                .isInstanceOf(SeedManifestException.class)
                .hasMessage("seed manifest " + file + ", identity 0: " + reason);
    }

    @Test
    @DisplayName("Identities that are not a list stop the seed with its path")
    void identitiesThatAreNotAListStopTheSeed() throws IOException {
        Path file = directory.resolve("manifest.json");
        Files.writeString(file, "{\"identities\": 3}");

        assertThatThrownBy(() -> seederOf(file).run())
                .isInstanceOf(SeedManifestException.class)
                .hasMessage("seed manifest " + file + " must hold an \"identities\" list");
    }

    @Test
    @DisplayName("An empty identities list stops the seed with its path")
    void anEmptyListOfIdentitiesStopsTheSeed() throws IOException {
        Path file = manifest();

        assertThatThrownBy(() -> seederOf(file).run())
                .isInstanceOf(SeedManifestException.class)
                .hasMessage("seed manifest " + file + " must hold at least one identity");
    }

    @Test
    @DisplayName("Two identities with the same id or handle stop the seed")
    @SuppressWarnings("unchecked")
    void twoIdentitiesWithTheSameIdOrHandleStopTheSeed() throws IOException {
        Path sameId = manifest(
                identity("00000000-0000-4000-a000-000000000001", "alice", "EUR", "1.00"),
                identity("00000000-0000-4000-a000-000000000001", "bob", "EUR", "1.00"));
        assertThatThrownBy(() -> seederOf(sameId).run())
                .hasMessage("seed manifest " + sameId
                        + ", identity 1: id 00000000-0000-4000-a000-000000000001 is used twice");

        Path sameHandle = manifest(
                identity("00000000-0000-4000-a000-000000000001", "alice", "EUR", "1.00"),
                identity("00000000-0000-4000-a000-000000000002", "alice", "EUR", "1.00"));
        assertThatThrownBy(() -> seederOf(sameHandle).run())
                .hasMessage("seed manifest " + sameHandle + ", identity 1: handle alice is used twice");
    }
}
