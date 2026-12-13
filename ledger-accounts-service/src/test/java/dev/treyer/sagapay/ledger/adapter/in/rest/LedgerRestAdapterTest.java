package dev.treyer.sagapay.ledger.adapter.in.rest;

import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.ledger.application.port.in.AccountIdsOutOfBoundsException;
import dev.treyer.sagapay.ledger.application.port.in.AccountNotFoundException;
import dev.treyer.sagapay.ledger.application.port.in.GetWalletUseCase;
import dev.treyer.sagapay.ledger.application.port.in.LimitOutOfBoundsException;
import dev.treyer.sagapay.ledger.application.port.in.ListPostingsUseCase;
import dev.treyer.sagapay.ledger.application.port.in.LookupAccountNamesUseCase;
import dev.treyer.sagapay.ledger.application.port.in.LookupAccountUseCase;
import dev.treyer.sagapay.ledger.application.port.in.UnknownHandleException;
import dev.treyer.sagapay.ledger.domain.AccountLookup;
import dev.treyer.sagapay.ledger.domain.Posting;
import dev.treyer.sagapay.ledger.domain.PostingCursor;
import dev.treyer.sagapay.ledger.domain.PostingLeg;
import dev.treyer.sagapay.ledger.domain.PostingPage;
import dev.treyer.sagapay.ledger.domain.WalletSnapshot;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotWritableException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Use cases are mocked, so no SQL runs here; security is tested separately. */
@WebMvcTest(LedgerRestAdapter.class)
@AutoConfigureMockMvc(addFilters = false)
@Import({CallerAccount.class, LedgerRestAdapterTest.ContractCheck.class})
class LedgerRestAdapterTest {

    @TestConfiguration
    static class ContractCheck {

        @Bean
        MockMvcBuilderCustomizer everyAnswerMatchesTheContract() {
            return builder -> builder.alwaysExpect(LedgerContractResponses.matchesTheContract());
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private WebApplicationContext context;

    @MockitoBean
    private GetWalletUseCase getWalletUseCase;

    @MockitoBean
    private ListPostingsUseCase listPostingsUseCase;

    @MockitoBean
    private LookupAccountUseCase lookupAccountUseCase;

    @MockitoBean
    private LookupAccountNamesUseCase lookupAccountNamesUseCase;

    // The filters are off, so the token's authentication is set the way the resource-server filter would.
    private static UUID signedInAsNewAccount() {
        UUID accountId = UUID.randomUUID();
        Jwt jwt = Jwt.withTokenValue("token")
                .header("alg", "none")
                .subject(accountId.toString())
                .build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
        return accountId;
    }

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void getWalletReturnsWalletSnapshot() throws Exception {
        UUID accountId = signedInAsNewAccount();
        WalletSnapshot snapshot = new WalletSnapshot(
                Money.newInstance("100.00", "EUR"),
                Money.newInstance("80.00", "EUR"),
                Money.newInstance("20.00", "EUR"));
        when(getWalletUseCase.getWallet(accountId)).thenReturn(snapshot);

        mockMvc.perform(get("/v1/wallet"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountId").value(accountId.toString()))
                .andExpect(jsonPath("$.balance.amount").value("100.0000"))
                .andExpect(jsonPath("$.available.amount").value("80.0000"))
                .andExpect(jsonPath("$.held.amount").value("20.0000"));
    }

    @Test
    void getWalletIgnoresAnAccountIdInTheQuery() throws Exception {
        UUID accountId = signedInAsNewAccount();
        WalletSnapshot snapshot = new WalletSnapshot(
                Money.newInstance("5.00", "EUR"), Money.newInstance("5.00", "EUR"), Money.newInstance("0.00", "EUR"));
        when(getWalletUseCase.getWallet(accountId)).thenReturn(snapshot);

        mockMvc.perform(get("/v1/wallet").param("accountId", UUID.randomUUID().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountId").value(accountId.toString()));
    }

    @Test
    void getWalletUnknownAccountReturns404WithAccountNotFoundCode() throws Exception {
        UUID accountId = signedInAsNewAccount();
        when(getWalletUseCase.getWallet(accountId)).thenThrow(new AccountNotFoundException(accountId));

        mockMvc.perform(get("/v1/wallet"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentType("application/problem+json"))
                .andExpect(content().json("""
                                {"title": "Not Found", "status": 404, "detail": "unknown account %s",
                                 "instance": "/v1/wallet", "code": "ACCOUNT_NOT_FOUND"}""".formatted(accountId), JsonCompareMode.STRICT));
    }

    @Test
    void listPostingsReturnsTheSubjectsPostingsEvenWhenAnotherAccountIsNamed() throws Exception {
        UUID accountId = signedInAsNewAccount();
        Posting posting =
                new Posting(UUID.randomUUID(), accountId, "transfer-1", PostingLeg.DEBIT, new BigDecimal("5.0000"));
        PostingPage page = new PostingPage(List.of(posting), "EUR", null);
        when(listPostingsUseCase.listPostings(eq(accountId), isNull(), isNull(), anyInt()))
                .thenReturn(page);

        mockMvc.perform(get("/v1/wallet/postings")
                        .param("accountId", UUID.randomUUID().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].refTransferId").value("transfer-1"))
                .andExpect(jsonPath("$.items[0].reason").value("TRANSFER_SETTLE"))
                .andExpect(jsonPath("$.nextCursor").value(nullValue()));
    }

    @Test
    void listPostingsPassesTheStartDateAndTheDecodedCursorToTheUseCase() throws Exception {
        UUID accountId = signedInAsNewAccount();
        PostingCursor after = new PostingCursor(Instant.parse("2026-11-02T10:15:30Z"), UUID.randomUUID());
        when(listPostingsUseCase.listPostings(accountId, Instant.parse("2026-11-01T00:00:00Z"), after, 10))
                .thenReturn(new PostingPage(List.of(), "EUR", null));

        mockMvc.perform(get("/v1/wallet/postings")
                        .param("from", "2026-11-01T00:00:00Z")
                        .param("cursor", PostingCursorCodec.encode(after))
                        .param("limit", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void listPostingsAnswersTheCursorOfTheNextPage() throws Exception {
        UUID accountId = signedInAsNewAccount();
        PostingCursor next = new PostingCursor(Instant.parse("2026-11-03T08:00:00Z"), UUID.randomUUID());
        when(listPostingsUseCase.listPostings(eq(accountId), isNull(), isNull(), anyInt()))
                .thenReturn(new PostingPage(List.of(), "EUR", next));

        mockMvc.perform(get("/v1/wallet/postings"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nextCursor").value(PostingCursorCodec.encode(next)));
    }

    @Test
    void listPostingsWithMalformedCursorReturns400WithInvalidCursorCode() throws Exception {
        signedInAsNewAccount();

        mockMvc.perform(get("/v1/wallet/postings").param("cursor", "not-a-valid-cursor"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType("application/problem+json"))
                .andExpect(content().json("""
                                {"title": "Bad Request", "status": 400, "detail": "malformed cursor",
                                 "instance": "/v1/wallet/postings", "code": "INVALID_CURSOR"}""", JsonCompareMode.STRICT));
    }

    @Test
    void lookupAccountReturnsAccountIdAndDisplayName() throws Exception {
        UUID accountId = UUID.randomUUID();
        when(lookupAccountUseCase.lookupByHandle("alice")).thenReturn(new AccountLookup(accountId, "Alice Martin"));

        mockMvc.perform(get("/v1/accounts:lookup").param("handle", "alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountId").value(accountId.toString()))
                .andExpect(jsonPath("$.displayName").value("Alice Martin"));
    }

    @Test
    void lookupAccountUnknownHandleReturns404WithRecipientNotFoundCode() throws Exception {
        when(lookupAccountUseCase.lookupByHandle("nobody")).thenThrow(new UnknownHandleException("nobody"));

        mockMvc.perform(get("/v1/accounts:lookup").param("handle", "nobody"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentType("application/problem+json"))
                .andExpect(jsonPath("$.code").value("RECIPIENT_NOT_FOUND"));
    }

    @Test
    void namesAnswersOneItemWithOnlyTheAccountIdAndTheDisplayNamePerKnownId() throws Exception {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        when(lookupAccountNamesUseCase.lookupNames(Set.of(alice, bob)))
                .thenReturn(List.of(new AccountLookup(alice, "Alice Martin"), new AccountLookup(bob, "Bob Durand")));

        mockMvc.perform(get("/v1/accounts:lookupNames").param("ids", alice.toString(), bob.toString()))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                                {"items": [
                                  {"accountId": "%s", "displayName": "Alice Martin"},
                                  {"accountId": "%s", "displayName": "Bob Durand"}
                                ]}""".formatted(alice, bob), JsonCompareMode.STRICT));
    }

    @Test
    void namesAsksTheUseCaseOnceForAnIdGivenTwice() throws Exception {
        UUID alice = UUID.randomUUID();
        when(lookupAccountNamesUseCase.lookupNames(Set.of(alice))).thenReturn(List.of());

        mockMvc.perform(get("/v1/accounts:lookupNames").param("ids", alice.toString(), alice.toString()))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"items\": []}", JsonCompareMode.STRICT));

        verify(lookupAccountNamesUseCase).lookupNames(Set.of(alice));
    }

    @Test
    void namesAcceptsExactlyFiftyIds() throws Exception {
        String[] ids =
                Stream.generate(UUID::randomUUID).limit(50).map(UUID::toString).toArray(String[]::new);
        when(lookupAccountNamesUseCase.lookupNames(anySet())).thenReturn(List.of());

        mockMvc.perform(get("/v1/accounts:lookupNames").param("ids", ids)).andExpect(status().isOk());
    }

    @Test
    void namesRefusesFiftyOneIds() throws Exception {
        String[] ids =
                Stream.generate(UUID::randomUUID).limit(51).map(UUID::toString).toArray(String[]::new);

        mockMvc.perform(get("/v1/accounts:lookupNames").param("ids", ids))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType("application/problem+json"))
                .andExpect(jsonPath("$.code").value("INVALID_ACCOUNT_IDS"))
                .andExpect(jsonPath("$.detail").value("ids must hold between 1 and 50 account ids"));
        verifyNoInteractions(lookupAccountNamesUseCase);
    }

    @Test
    void namesRefusesFiftyOneIdsEvenWhenRepeated() throws Exception {
        String id = UUID.randomUUID().toString();
        String[] ids = Stream.generate(() -> id).limit(51).toArray(String[]::new);

        mockMvc.perform(get("/v1/accounts:lookupNames").param("ids", ids))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ACCOUNT_IDS"))
                .andExpect(jsonPath("$.detail").value("ids must hold between 1 and 50 account ids"));
    }

    @Test
    void namesPassesARequestWithoutIdsToTheUseCaseAndAnswersItsRefusal() throws Exception {
        when(lookupAccountNamesUseCase.lookupNames(Set.of())).thenThrow(new AccountIdsOutOfBoundsException());

        mockMvc.perform(get("/v1/accounts:lookupNames"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType("application/problem+json"))
                .andExpect(jsonPath("$.code").value("INVALID_ACCOUNT_IDS"))
                .andExpect(jsonPath("$.detail").value("ids must hold between 1 and 50 account ids"));
    }

    @Test
    void listPostingsAnswersALimitOverTheContractBoundAsMalformed() throws Exception {
        signedInAsNewAccount();

        mockMvc.perform(get("/v1/wallet/postings").param("limit", "501"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType("application/problem+json"))
                .andExpect(content().json("""
                                {"title": "Bad Request", "status": 400, "detail": "listPostings.limit: must be less than or equal to 500",
                                 "instance": "/v1/wallet/postings", "code": "MALFORMED_REQUEST"}""", JsonCompareMode.STRICT));
        verifyNoInteractions(listPostingsUseCase);
    }

    @Test
    void listPostingsAnswersALimitUnderTheContractBoundAsMalformed() throws Exception {
        signedInAsNewAccount();

        mockMvc.perform(get("/v1/wallet/postings").param("limit", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType("application/problem+json"))
                .andExpect(content().json("""
                                {"title": "Bad Request", "status": 400, "detail": "listPostings.limit: must be greater than or equal to 1",
                                 "instance": "/v1/wallet/postings", "code": "MALFORMED_REQUEST"}""", JsonCompareMode.STRICT));
        verifyNoInteractions(listPostingsUseCase);
    }

    @Test
    void listPostingsAnswersTheUseCaseRefusalOfTheLimitAsMalformed() throws Exception {
        UUID accountId = signedInAsNewAccount();
        when(listPostingsUseCase.listPostings(eq(accountId), isNull(), isNull(), eq(100)))
                .thenThrow(new LimitOutOfBoundsException(100, 50));

        mockMvc.perform(get("/v1/wallet/postings").param("limit", "100"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType("application/problem+json"))
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"))
                .andExpect(jsonPath("$.detail").value("limit must be between 1 and 50, was 100"));
    }

    @Test
    void namesRefusesAnEmptyIdsValue() throws Exception {
        mockMvc.perform(get("/v1/accounts:lookupNames").param("ids", ""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ACCOUNT_IDS"))
                .andExpect(jsonPath("$.detail").value("ids must hold between 1 and 50 account ids"));
        verifyNoInteractions(lookupAccountNamesUseCase);
    }

    @Test
    void namesRefusesAMalformedIdAmongValidOnes() throws Exception {
        mockMvc.perform(get("/v1/accounts:lookupNames")
                        .param("ids", UUID.randomUUID().toString(), "not-a-uuid"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType("application/problem+json"))
                .andExpect(jsonPath("$.code").value("INVALID_ACCOUNT_IDS"))
                .andExpect(jsonPath("$.detail").value("ids must all be UUIDs"));
        verifyNoInteractions(lookupAccountNamesUseCase);
    }

    @Test
    void namesRefusesAnIdThatTheJdkReadsButIsNotCanonical() throws Exception {
        mockMvc.perform(get("/v1/accounts:lookupNames").param("ids", "1-1-1-1-1"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType("application/problem+json"))
                .andExpect(jsonPath("$.code").value("INVALID_ACCOUNT_IDS"))
                .andExpect(jsonPath("$.detail").value("ids must all be UUIDs"));
        verifyNoInteractions(lookupAccountNamesUseCase);
    }

    @Test
    void lookupAccountWithoutAHandleIsAnsweredAsMalformed() throws Exception {
        mockMvc.perform(get("/v1/accounts:lookup"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType("application/problem+json"))
                .andExpect(content().json("""
                                {"title": "Bad Request", "status": 400,
                                 "detail": "Required parameter 'handle' is not present.",
                                 "instance": "/v1/accounts:lookup", "code": "MALFORMED_REQUEST"}""", JsonCompareMode.STRICT));
        verifyNoInteractions(lookupAccountUseCase);
    }

    @Test
    void listPostingsWithAStartThatIsNotADateIsAnsweredAsMalformed() throws Exception {
        signedInAsNewAccount();

        mockMvc.perform(get("/v1/wallet/postings").param("from", "yesterday"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType("application/problem+json"))
                .andExpect(content().json("""
                                {"title": "Bad Request", "status": 400,
                                 "detail": "Failed to convert 'from' with value: 'yesterday'",
                                 "instance": "/v1/wallet/postings", "code": "MALFORMED_REQUEST"}""", JsonCompareMode.STRICT));
        verifyNoInteractions(listPostingsUseCase);
    }

    @Test
    void listPostingsWithALimitThatIsNotANumberIsAnsweredAsMalformed() throws Exception {
        signedInAsNewAccount();

        mockMvc.perform(get("/v1/wallet/postings").param("limit", "ten"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType("application/problem+json"))
                .andExpect(content().json("""
                                {"title": "Bad Request", "status": 400,
                                 "detail": "Failed to convert 'limit' with value: 'ten'",
                                 "instance": "/v1/wallet/postings", "code": "MALFORMED_REQUEST"}""", JsonCompareMode.STRICT));
        verifyNoInteractions(listPostingsUseCase);
    }

    static Stream<Arguments> unexpectedFailures() {
        return Stream.of(
                Arguments.of("an unexpected exception", new IllegalStateException("connection pool exhausted")),
                Arguments.of("a bare illegal argument", new IllegalArgumentException("bad value in a query")),
                Arguments.of(
                        "a server failure Spring answers itself",
                        new HttpMessageNotWritableException("cannot write the wallet")),
                Arguments.of(
                        "an error status Spring answers that no operation declares",
                        new ResponseStatusException(HttpStatus.CONFLICT, "state changed under the request")));
    }

    @ParameterizedTest(name = "{0} is answered as 500 without its message")
    @MethodSource("unexpectedFailures")
    void anUnexpectedFailureIsAnsweredAsAnInternalErrorWithoutItsMessage(String ignoredName, RuntimeException failure)
            throws Exception {
        UUID accountId = signedInAsNewAccount();
        when(getWalletUseCase.getWallet(accountId)).thenThrow(failure);

        mockMvc.perform(get("/v1/wallet"))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentType("application/problem+json"))
                .andExpect(content().json("""
                                {"title": "Internal Server Error", "status": 500,
                                 "detail": "unexpected error", "instance": "/v1/wallet", "code": "INTERNAL_ERROR"}""", JsonCompareMode.STRICT));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(
            strings = {"/v1/users/lookup?handle=alice", "/v1/users/names?ids=0a1b2c3d-0000-4000-8000-0000000000aa"})
    void aPathWithAVerbSegmentAnswers404(String path) throws Exception {
        // Built by hand: the shared MockMvc fails on any path the contract does not have.
        MockMvc uncheckedMockMvc = MockMvcBuilders.webAppContextSetup(context).build();

        uncheckedMockMvc.perform(get(path)).andExpect(status().isNotFound());

        verifyNoInteractions(lookupAccountUseCase, lookupAccountNamesUseCase);
    }

    @Test
    void anAnswerTheContractDoesNotDeclareFailsTheTest() {
        assertThatThrownBy(() -> mockMvc.perform(get("/v1/accounts")))
                .isInstanceOf(AssertionError.class)
                .hasMessageStartingWith("[answer of GET /v1/accounts against the contract]")
                .hasMessageContaining("validation.request.path.missing");
    }
}
