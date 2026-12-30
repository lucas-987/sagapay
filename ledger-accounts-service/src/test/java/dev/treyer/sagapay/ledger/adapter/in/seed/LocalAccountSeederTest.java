package dev.treyer.sagapay.ledger.adapter.in.seed;

import dev.treyer.sagapay.ledger.application.port.in.AccountHandleTakenException;
import dev.treyer.sagapay.ledger.application.port.in.AccountRegistration;
import dev.treyer.sagapay.ledger.application.port.in.RegisterAccountUseCase;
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
import java.util.List;
import java.util.Map;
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

    private final RegisterAccountUseCase registerAccountUseCase = mock(RegisterAccountUseCase.class);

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
        return new LocalAccountSeeder(registerAccountUseCase, new SeedProperties(manifest.toString()));
    }

    @Test
    @DisplayName("Each identity of the manifest is created with its id, handle, name, currency and opening balance")
    @SuppressWarnings("unchecked")
    void eachIdentityIsCreatedWithItsFields() throws IOException {
        when(registerAccountUseCase.registerAccount(any())).thenReturn(AccountRegistration.REGISTERED);
        Path file = manifest(
                identity("00000000-0000-4000-a000-000000000001", "alice", "EUR", "0.00"),
                identity("00000000-0000-4000-a000-000000000002", "bob", "USD", "4.50"));

        seederOf(file).run();

        ArgumentCaptor<Account> created = ArgumentCaptor.forClass(Account.class);
        verify(registerAccountUseCase, times(2)).registerAccount(created.capture());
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
        when(registerAccountUseCase.registerAccount(any())).thenReturn(AccountRegistration.REGISTERED);
        Path file = manifest(identity("00000000-0000-4000-a000-000000000001", "alice", "CLF", "1.2345"));

        seederOf(file).run();

        ArgumentCaptor<Account> created = ArgumentCaptor.forClass(Account.class);
        verify(registerAccountUseCase).registerAccount(created.capture());
        assertThat(created.getValue().getBalance()).isEqualTo(new BigDecimal("1.2345"));
    }

    @Test
    @DisplayName("An account already registered does not stop the others from being registered")
    @SuppressWarnings("unchecked")
    void anAccountAlreadyRegisteredDoesNotStopTheOthers() throws IOException {
        when(registerAccountUseCase.registerAccount(any())).thenReturn(AccountRegistration.ALREADY_REGISTERED);
        Path file = manifest(
                identity("00000000-0000-4000-a000-000000000013", "marco", "EUR", "150000.00"),
                identity("00000000-0000-4000-a000-000000000001", "alice", "EUR", "1.00"));

        seederOf(file).run();

        ArgumentCaptor<Account> registered = ArgumentCaptor.forClass(Account.class);
        verify(registerAccountUseCase, times(2)).registerAccount(registered.capture());
        assertThat(registered.getAllValues()).extracting(Account::getHandle).containsExactly("marco", "alice");
    }

    @Test
    @DisplayName("A handle taken by another id stops the seed, naming the handle and both ids")
    @SuppressWarnings("unchecked")
    void aHandleTakenByAnotherIdStopsTheSeed() throws IOException {
        AccountHandleTakenException taken =
                new AccountHandleTakenException("marco", UUID.fromString("00000000-0000-4000-a000-0000000000ff"));
        when(registerAccountUseCase.registerAccount(any())).thenThrow(taken);
        Path file = manifest(
                identity("00000000-0000-4000-a000-000000000013", "marco", "EUR", "1.00"),
                identity("00000000-0000-4000-a000-000000000001", "alice", "EUR", "1.00"));

        assertThatThrownBy(() -> seederOf(file).run())
                .isInstanceOf(SeedManifestException.class)
                .hasMessage("seed manifest " + file + ": the account marco exists with id "
                        + "00000000-0000-4000-a000-0000000000ff but the manifest gives "
                        + "00000000-0000-4000-a000-000000000013; reset the local database or fix the manifest")
                .hasCause(taken);
        verify(registerAccountUseCase, times(1)).registerAccount(any());
    }

    @Test
    @DisplayName("A manifest that cannot be read stops the seed with its path")
    void aMissingManifestStopsTheSeedWithItsPath() {
        Path missing = directory.resolve("absent.json");

        assertThatThrownBy(() -> seederOf(missing).run())
                .isInstanceOf(SeedManifestException.class)
                .hasMessage("seed manifest " + missing + " cannot be read")
                .hasCauseInstanceOf(IOException.class);
        verify(registerAccountUseCase, never()).registerAccount(any());
    }

    @Test
    @DisplayName("A manifest that is not JSON stops the seed with its path")
    void aManifestThatIsNotJsonStopsTheSeedWithItsPath() throws IOException {
        Path file = directory.resolve("manifest.json");
        Files.writeString(file, "{");

        assertThatThrownBy(() -> seederOf(file).run())
                .isInstanceOf(SeedManifestException.class)
                .hasMessage("seed manifest " + file + " is not valid JSON");
        verify(registerAccountUseCase, never()).registerAccount(any());
    }

    @Test
    @DisplayName("A manifest without an identities list stops the seed with its path")
    void aManifestWithoutIdentitiesStopsTheSeed() throws IOException {
        Path file = directory.resolve("manifest.json");
        Files.writeString(file, "{}");

        assertThatThrownBy(() -> seederOf(file).run())
                .isInstanceOf(SeedManifestException.class)
                .hasMessage("seed manifest " + file + ": identities must be a list of at least one identity");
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
        verify(registerAccountUseCase, never()).registerAccount(any());
    }

    @ParameterizedTest(name = "{0} {1}")
    @CsvSource({
        "80.5, JPY, amount has more decimals than JPY allows",
        "1.005, EUR, amount has more decimals than EUR allows",
        "10000000000000000, EUR, amount has more than 16 digits before the point",
        "1.00, ABC, unknown currency code ABC"
    })
    @DisplayName("An opening balance its currency cannot hold stops the seed before any account is created")
    void anOpeningBalanceItsCurrencyCannotHoldStopsTheSeed(String openingBalance, String currency, String reason)
            throws IOException {
        Path file = manifest(
                identity("00000000-0000-4000-a000-000000000001", "alice", "EUR", "1.00"),
                identity("00000000-0000-4000-a000-000000000002", "bob", currency, openingBalance));

        assertThatThrownBy(() -> seederOf(file).run())
                .isInstanceOf(SeedManifestException.class)
                .hasMessage("seed manifest " + file + ", identity 1: openingBalance " + openingBalance
                        + " is not a valid amount of " + currency + ": " + reason)
                .hasCauseExactlyInstanceOf(IllegalArgumentException.class);
        verify(registerAccountUseCase, never()).registerAccount(any());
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
                .hasMessage("seed manifest " + file + ": identities must be a list of at least one identity");
    }

    @Test
    @DisplayName("An empty identities list stops the seed with its path")
    void anEmptyListOfIdentitiesStopsTheSeed() throws IOException {
        Path file = manifest();

        assertThatThrownBy(() -> seederOf(file).run())
                .isInstanceOf(SeedManifestException.class)
                .hasMessage("seed manifest " + file + ": identities must be a list of at least one identity");
    }

    @Test
    @DisplayName("A field the manifest does not define stops the seed")
    void aFieldTheManifestDoesNotDefineStopsTheSeed() throws IOException {
        Path file = directory.resolve("manifest.json");
        Files.writeString(
                file,
                JsonMapper.builder()
                        .build()
                        .writeValueAsString(Map.of(
                                "identities",
                                List.of(identity("00000000-0000-4000-a000-000000000001", "alice", "EUR", "1.00")),
                                "accounts",
                                List.of())));

        assertThatThrownBy(() -> seederOf(file).run())
                .isInstanceOf(SeedManifestException.class)
                .hasMessage("seed manifest " + file + ": accounts is not a field of the manifest");
    }

    @Test
    @DisplayName("A field an identity does not define stops the seed")
    @SuppressWarnings("unchecked")
    void aFieldAnIdentityDoesNotDefineStopsTheSeed() throws IOException {
        Map<String, Object> identity =
                new HashMap<>(identity("00000000-0000-4000-a000-000000000001", "alice", "EUR", "1.00"));
        identity.put("email", "alice@example.com");
        Path file = manifest(identity);

        assertThatThrownBy(() -> seederOf(file).run())
                .isInstanceOf(SeedManifestException.class)
                .hasMessage("seed manifest " + file + ", identity 0: email is not a field of an identity");
    }

    @Test
    @DisplayName("An identity that is not an object stops the seed")
    void anIdentityThatIsNotAnObjectStopsTheSeed() throws IOException {
        Path file = directory.resolve("manifest.json");
        Files.writeString(file, "{\"identities\": [\"alice\"]}");

        assertThatThrownBy(() -> seederOf(file).run())
                .isInstanceOf(SeedManifestException.class)
                .hasMessage("seed manifest " + file + ", identity 0: an identity must be an object");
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
