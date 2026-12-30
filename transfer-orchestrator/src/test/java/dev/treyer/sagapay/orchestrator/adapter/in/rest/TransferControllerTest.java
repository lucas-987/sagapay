package dev.treyer.sagapay.orchestrator.adapter.in.rest;

import com.jayway.jsonpath.JsonPath;
import dev.treyer.sagapay.common.domain.Money;
import dev.treyer.sagapay.orchestrator.application.port.in.AdvanceTransferUseCase;
import dev.treyer.sagapay.orchestrator.application.port.in.ConfirmTransferUseCase;
import dev.treyer.sagapay.orchestrator.application.port.in.GetTransferQuery;
import dev.treyer.sagapay.orchestrator.application.port.in.InitiateTransferUseCase;
import dev.treyer.sagapay.orchestrator.application.port.in.ListTransfersQuery;
import dev.treyer.sagapay.orchestrator.application.port.in.PostClearedTransferUseCase;
import dev.treyer.sagapay.orchestrator.application.port.in.TransferNotFoundException;
import dev.treyer.sagapay.orchestrator.application.port.in.TransferPageSizeOutOfBoundsException;
import dev.treyer.sagapay.orchestrator.config.ResourceServerSecurityConfig;
import dev.treyer.sagapay.orchestrator.domain.ConfirmationCodeInvalidException;
import dev.treyer.sagapay.orchestrator.domain.ConfirmationExpiredException;
import dev.treyer.sagapay.orchestrator.domain.Transfer;
import dev.treyer.sagapay.orchestrator.domain.TransferIdempotencyKeyReusedException;
import dev.treyer.sagapay.orchestrator.domain.TransferNotBlockedException;
import dev.treyer.sagapay.orchestrator.domain.TransferSagaStep;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageNotWritableException;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultMatcher;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** A {@link SyncTaskExecutor} runs the background {@code advance()} inline, so the tests can
 * observe it. The caller is the subject of the token the request carries. */
@WebMvcTest(TransferController.class)
@Import({
    TransferControllerTest.SyncExecutorConfig.class,
    ResourceServerSecurityConfig.class,
    TransferControllerTest.ContractCheck.class
})
@ExtendWith(OutputCaptureExtension.class)
class TransferControllerTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final String[] KEYS_OF_TRANSFER = {
        "id", "senderId", "recipientId", "amount", "note", "status", "failureReason", "createdAt", "updatedAt"
    };
    private static final String[] KEYS_OF_DETAIL = {
        "id",
        "senderId",
        "recipientId",
        "amount",
        "note",
        "status",
        "failureReason",
        "createdAt",
        "updatedAt",
        "steps",
        "confirmationDeadline"
    };

    private static final String VALID_BODY = """
            {"toUserId": "%s", "amount": {"currency": "EUR", "amount": "80.00"}, "note": "pizza"}""";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private WebApplicationContext context;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @MockitoBean
    private InitiateTransferUseCase initiateTransferUseCase;

    @MockitoBean
    private AdvanceTransferUseCase advanceTransferUseCase;

    @MockitoBean
    private ListTransfersQuery listTransfersQuery;

    @MockitoBean
    private GetTransferQuery getTransferQuery;

    @MockitoBean
    private ConfirmTransferUseCase confirmTransferUseCase;

    @MockitoBean
    private PostClearedTransferUseCase postClearedTransferUseCase;

    private static Transfer newTransfer(UUID senderId, UUID recipientId) {
        return new Transfer(
                UUID.randomUUID(),
                UUID.randomUUID(),
                senderId,
                senderId,
                recipientId,
                recipientId,
                new BigDecimal("80.0000"),
                "EUR",
                "pizza",
                Instant.now());
    }

    @Test
    void initiateTransferReturns202AndDispatchesAdvanceWhenNewlyCreated() throws Exception {
        UUID senderId = UUID.randomUUID();
        UUID recipientId = UUID.randomUUID();
        Transfer transfer = newTransfer(senderId, recipientId);
        when(initiateTransferUseCase.initiateTransfer(
                        eq(senderId),
                        eq(senderId),
                        eq(recipientId),
                        eq(recipientId),
                        any(Money.class),
                        any(UUID.class),
                        eq("pizza")))
                .thenReturn(new InitiateTransferUseCase.Result(transfer, true));

        mockMvc.perform(post("/v1/transfers")
                        .with(token(senderId))
                        .header("Idempotency-Key", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_BODY.formatted(recipientId)))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.id").value(transfer.getId().toString()))
                .andExpect(jsonPath("$.status").value("INITIATED"));

        verify(advanceTransferUseCase).advanceTransfer(transfer.getId());
    }

    @Test
    void initiateTransferReturns202AndDoesNotDispatchAdvanceOnRepeat() throws Exception {
        UUID senderId = UUID.randomUUID();
        UUID recipientId = UUID.randomUUID();
        Transfer transfer = newTransfer(senderId, recipientId);
        when(initiateTransferUseCase.initiateTransfer(
                        eq(senderId),
                        eq(senderId),
                        eq(recipientId),
                        eq(recipientId),
                        any(Money.class),
                        any(UUID.class),
                        eq("pizza")))
                .thenReturn(new InitiateTransferUseCase.Result(transfer, false));

        mockMvc.perform(post("/v1/transfers")
                        .with(token(senderId))
                        .header("Idempotency-Key", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_BODY.formatted(recipientId)))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.id").value(transfer.getId().toString()));

        verify(advanceTransferUseCase, never()).advanceTransfer(any());
    }

    @Test
    void initiateTransferWithoutIdempotencyKeyReturns400() throws Exception {
        mockMvc.perform(post("/v1/transfers")
                        .with(token(UUID.randomUUID()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_BODY.formatted(UUID.randomUUID())))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(content().json("""
                                {"title": "Bad Request", "status": 400,
                                 "detail": "Required header 'Idempotency-Key' is not present.",
                                 "instance": "/v1/transfers", "code": "MALFORMED_REQUEST"}""", JsonCompareMode.STRICT));

        verify(initiateTransferUseCase, never()).initiateTransfer(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void initiateTransferWithAKeyAlreadyUsedForAnotherRequestReturns422() throws Exception {
        UUID key = UUID.fromString("0a1b2c3d-0000-4000-8000-0000000000e5");
        when(initiateTransferUseCase.initiateTransfer(any(), any(), any(), any(), any(), eq(key), any()))
                .thenThrow(new TransferIdempotencyKeyReusedException(key));

        mockMvc.perform(post("/v1/transfers")
                        .with(token(CALLER_ID))
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_BODY.formatted(UUID.randomUUID())))
                .andExpect(status().isUnprocessableContent())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(content().json("""
                                {"title": "Unprocessable Content", "status": 422,
                                 "detail": "idempotency key %s was already used for a different transfer",
                                 "instance": "/v1/transfers", "code": "IDEMPOTENCY_KEY_REUSED"}""".formatted(key), JsonCompareMode.STRICT));
        verify(advanceTransferUseCase, never()).advanceTransfer(any());
    }

    @Test
    void initiateTransferWithABodyThatIsNotJsonIsAnsweredAsMalformed() throws Exception {
        mockMvc.perform(post("/v1/transfers")
                        .with(token(UUID.randomUUID()))
                        .header("Idempotency-Key", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{not json"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(content().json("""
                                {"title": "Bad Request", "status": 400, "detail": "Failed to read request",
                                 "instance": "/v1/transfers", "code": "MALFORMED_REQUEST"}""", JsonCompareMode.STRICT));

        verify(initiateTransferUseCase, never()).initiateTransfer(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void initiateTransferNamingTheRecipientByHandleOnlyReturns400AndCreatesNothing() throws Exception {
        mockMvc.perform(post("/v1/transfers")
                        .with(token(UUID.randomUUID()))
                        .header("Idempotency-Key", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"toHandle": "@ines", "amount": {"currency": "EUR", "amount": "80.00"}}"""))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(content().json("""
                                {"title": "Bad Request", "status": 400, "detail": "Invalid request content.",
                                 "instance": "/v1/transfers", "code": "MALFORMED_REQUEST"}""", JsonCompareMode.STRICT));

        verify(initiateTransferUseCase, never()).initiateTransfer(any(), any(), any(), any(), any(), any(), any());
    }

    // The first two break the pattern of the contract, the last two only the rules of Money.
    @ParameterizedTest(name = "a send of \"{0}\" {1} returns 400 and creates nothing")
    @CsvSource({
        "1e3, EUR, Invalid request content.",
        "-5, EUR, Invalid request content.",
        "80.001, EUR, malformed amount: 80.001 EUR",
        "80.5, JPY, malformed amount: 80.5 JPY"
    })
    void initiateTransferWithAnInvalidAmountReturns400AndCreatesNothing(String amount, String currency, String detail)
            throws Exception {
        mockMvc.perform(post("/v1/transfers")
                        .with(token(CALLER_ID))
                        .header("Idempotency-Key", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"toUserId": "%s", "amount": {"currency": "%s", "amount": "%s"}}""".formatted(UUID.randomUUID(), currency, amount)))
                .andExpect(answeredAsProblem(400, "Bad Request", detail, "/v1/transfers", "MALFORMED_REQUEST"));

        verify(initiateTransferUseCase, never()).initiateTransfer(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void initiateTransferAcceptsTrailingZerosPastTheDecimalsOfTheCurrency() throws Exception {
        UUID recipientId = UUID.randomUUID();
        when(initiateTransferUseCase.initiateTransfer(
                        any(), any(), any(), any(), eq(Money.newInstance("80", "EUR")), any(), any()))
                .thenReturn(new InitiateTransferUseCase.Result(newTransfer(CALLER_ID, recipientId), false));

        mockMvc.perform(post("/v1/transfers")
                        .with(token(CALLER_ID))
                        .header("Idempotency-Key", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"toUserId": "%s", "amount": {"currency": "EUR", "amount": "80.0000"}}""".formatted(recipientId)))
                .andExpect(status().isAccepted());
    }

    private static final String NO_TOKEN_CHALLENGE =
            "Bearer resource_metadata=\"http://localhost/.well-known/oauth-protected-resource\"";

    private static ResultMatcher allOf(ResultMatcher... matchers) {
        return result -> {
            for (ResultMatcher matcher : matchers) {
                matcher.match(result);
            }
        };
    }

    private static ResultMatcher refusedAsUnauthenticated() {
        return allOf(
                status().isUnauthorized(),
                header().string("WWW-Authenticate", NO_TOKEN_CHALLENGE),
                content().string(""));
    }

    private static ResultMatcher answeredAsProblem(int status, String title, String detail, String path, String code) {
        return allOf(
                status().is(status),
                content().contentType(MediaType.APPLICATION_PROBLEM_JSON),
                content().json("""
                                {"title": "%s", "status": %d, "detail": "%s", "instance": "%s", "code": "%s"}""".formatted(title, status, detail, path, code), JsonCompareMode.STRICT));
    }

    private static RequestPostProcessor token(UUID subject) {
        return jwt().jwt(jwt -> jwt.subject(subject.toString()));
    }

    @Test
    void initiateTransferTakesTheSenderFromTheTokenWhateverTheHeaderClaims() throws Exception {
        UUID senderId = UUID.randomUUID();
        UUID recipientId = UUID.randomUUID();
        Transfer transfer = newTransfer(senderId, recipientId);
        when(initiateTransferUseCase.initiateTransfer(
                        eq(senderId),
                        eq(senderId),
                        eq(recipientId),
                        eq(recipientId),
                        any(Money.class),
                        any(UUID.class),
                        eq("pizza")))
                .thenReturn(new InitiateTransferUseCase.Result(transfer, true));

        mockMvc.perform(post("/v1/transfers")
                        .with(token(senderId))
                        .header("X-User-Id", UUID.randomUUID())
                        .header("Idempotency-Key", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_BODY.formatted(recipientId)))
                .andExpect(status().isAccepted());
    }

    @Test
    void initiateTransferWithoutATokenReturns401AndCreatesNothing() throws Exception {
        mockMvc.perform(post("/v1/transfers")
                        .header("X-User-Id", UUID.randomUUID())
                        .header("Idempotency-Key", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_BODY.formatted(UUID.randomUUID())))
                .andExpect(refusedAsUnauthenticated());

        verify(initiateTransferUseCase, never()).initiateTransfer(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void initiateTransferWithATokenWhoseSubjectIsNotAUuidReturns401AndCreatesNothing(CapturedOutput output)
            throws Exception {
        mockMvc.perform(post("/v1/transfers")
                        .with(jwt().jwt(jwt -> jwt.subject("not-a-uuid")))
                        .header("Idempotency-Key", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_BODY.formatted(UUID.randomUUID())))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(content().string(""));

        verify(initiateTransferUseCase, never()).initiateTransfer(any(), any(), any(), any(), any(), any(), any());
        assertThat(output.getOut()).contains("\"message\":\"request refused, caller not identified\"");
    }

    @Test
    void initiateTransferWithATokenWithoutSubjectReturns401AndCreatesNothing() throws Exception {
        mockMvc.perform(post("/v1/transfers")
                        .with(jwt().jwt(jwt -> jwt.claim("scope", "any").claims(claims -> claims.remove("sub"))))
                        .header("Idempotency-Key", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_BODY.formatted(UUID.randomUUID())))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(content().string(""));

        verify(initiateTransferUseCase, never()).initiateTransfer(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void getTransferWithATokenOfNeitherPartyReturns404() throws Exception {
        UUID transferId = UUID.randomUUID();
        UUID stranger = UUID.randomUUID();
        when(getTransferQuery.getTransfer(transferId, stranger)).thenThrow(new TransferNotFoundException(transferId));

        mockMvc.perform(get("/v1/transfers/{id}", transferId).with(token(stranger)))
                .andExpect(answeredAsProblem(
                        404,
                        "Not Found",
                        "unknown transfer " + transferId,
                        "/v1/transfers/" + transferId,
                        "TRANSFER_NOT_FOUND"));
    }

    @Test
    void confirmWithATokenOfTheRecipientReturns404AndPostsNothing() throws Exception {
        UUID transferId = UUID.randomUUID();
        UUID recipient = UUID.randomUUID();
        when(confirmTransferUseCase.confirmTransfer(transferId, recipient, "tok"))
                .thenThrow(new TransferNotFoundException(transferId));

        mockMvc.perform(post("/v1/transfers/{id}:confirm", transferId)
                        .with(token(recipient))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CONFIRM_BODY))
                .andExpect(answeredAsProblem(
                        404,
                        "Not Found",
                        "unknown transfer " + transferId,
                        "/v1/transfers/" + transferId + ":confirm",
                        "TRANSFER_NOT_FOUND"));

        verify(postClearedTransferUseCase, never()).postClearedTransfer(any());
    }

    private static final String CONFIRM_BODY = """
            {"verificationToken": "tok"}""";

    private static final UUID CALLER_ID = UUID.fromString("0a1b2c3d-0000-4000-8000-0000000000aa");

    private org.springframework.test.web.servlet.ResultActions confirm(UUID transferId) throws Exception {
        return mockMvc.perform(post("/v1/transfers/{id}:confirm", transferId)
                .with(token(CALLER_ID))
                .contentType(MediaType.APPLICATION_JSON)
                .content(CONFIRM_BODY));
    }

    private static String confirmProblem(int status, String title, String detail, String code, UUID transferId) {
        return """
                {"title": "%s", "status": %d, "detail": "%s",
                 "instance": "/v1/transfers/%s:confirm", "code": "%s"}""".formatted(title, status, detail, transferId, code);
    }

    @Test
    void confirmBlockedTransferReturns202AndPostsTheTransferInTheBackground() throws Exception {
        Transfer transfer = newTransfer(UUID.randomUUID(), UUID.randomUUID());
        when(confirmTransferUseCase.confirmTransfer(transfer.getId(), CALLER_ID, "tok"))
                .thenReturn(transfer);

        confirm(transfer.getId())
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.id").value(transfer.getId().toString()));

        verify(postClearedTransferUseCase).postClearedTransfer(transfer.getId());
    }

    @Test
    void confirmAnswersTheSenderWithTheCauseOfTheTransfer() throws Exception {
        Transfer transfer = newTransfer(CALLER_ID, UUID.randomUUID());
        org.springframework.test.util.ReflectionTestUtils.setField(
                transfer,
                "failureReason",
                dev.treyer.sagapay.orchestrator.domain.TransferFailureReason.VERIFICATION_EXPIRED);
        when(confirmTransferUseCase.confirmTransfer(transfer.getId(), CALLER_ID, "tok"))
                .thenReturn(transfer);

        confirm(transfer.getId())
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.failureReason").value("VERIFICATION_EXPIRED"));
    }

    @Test
    void confirmingAnUnknownTransferReturns404WithTransferNotFoundCode() throws Exception {
        UUID transferId = UUID.randomUUID();
        when(confirmTransferUseCase.confirmTransfer(transferId, CALLER_ID, "tok"))
                .thenThrow(new TransferNotFoundException(transferId));

        confirm(transferId)
                .andExpect(status().isNotFound())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(content()
                        .json(
                                confirmProblem(
                                        404,
                                        "Not Found",
                                        "unknown transfer " + transferId,
                                        "TRANSFER_NOT_FOUND",
                                        transferId),
                                true));
        verify(postClearedTransferUseCase, never()).postClearedTransfer(any());
    }

    @Test
    void confirmingATransferNotBlockedReturns409WithTransferNotBlockedCode() throws Exception {
        UUID transferId = UUID.randomUUID();
        when(confirmTransferUseCase.confirmTransfer(transferId, CALLER_ID, "tok"))
                .thenThrow(new TransferNotBlockedException(transferId));

        confirm(transferId)
                .andExpect(status().isConflict())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(content()
                        .json(
                                confirmProblem(
                                        409,
                                        "Conflict",
                                        "transfer " + transferId + " is not BLOCKED",
                                        "TRANSFER_NOT_BLOCKED",
                                        transferId),
                                true));
        verify(postClearedTransferUseCase, never()).postClearedTransfer(any());
    }

    @Test
    void confirmingAfterTheWindowClosedReturns410WithVerificationExpiredCode() throws Exception {
        UUID transferId = UUID.randomUUID();
        when(confirmTransferUseCase.confirmTransfer(transferId, CALLER_ID, "tok"))
                .thenThrow(new ConfirmationExpiredException(transferId));

        confirm(transferId)
                .andExpect(status().isGone())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(content()
                        .json(
                                confirmProblem(
                                        410,
                                        "Gone",
                                        "the confirmation window of transfer " + transferId + " has closed",
                                        "VERIFICATION_EXPIRED",
                                        transferId),
                                true));
        verify(postClearedTransferUseCase, never()).postClearedTransfer(any());
    }

    @Test
    void confirmingWithAWrongCodeReturns422WithInvalidVerificationCodeCode() throws Exception {
        UUID transferId = UUID.randomUUID();
        when(confirmTransferUseCase.confirmTransfer(transferId, CALLER_ID, "tok"))
                .thenThrow(new ConfirmationCodeInvalidException(transferId));

        confirm(transferId)
                .andExpect(status().isUnprocessableContent())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(content()
                        .json(
                                confirmProblem(
                                        422,
                                        "Unprocessable Content",
                                        "wrong verification code for transfer " + transferId,
                                        "INVALID_VERIFICATION_CODE",
                                        transferId),
                                true));
        verify(postClearedTransferUseCase, never()).postClearedTransfer(any());
    }

    @Test
    void getTransferWithoutATokenReturns401() throws Exception {
        UUID id = UUID.randomUUID();

        mockMvc.perform(get("/v1/transfers/{id}", id)).andExpect(refusedAsUnauthenticated());

        verify(getTransferQuery, never()).getTransfer(any(), any());
    }

    @Test
    void confirmWithoutATokenReturns401AndConfirmsNothing() throws Exception {
        UUID id = UUID.randomUUID();

        mockMvc.perform(post("/v1/transfers/{id}:confirm", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CONFIRM_BODY))
                .andExpect(refusedAsUnauthenticated());

        verify(confirmTransferUseCase, never()).confirmTransfer(any(), any(), any());
    }

    @Test
    void listTransfersWithoutATokenReturns401() throws Exception {
        mockMvc.perform(get("/v1/transfers")).andExpect(refusedAsUnauthenticated());

        verify(listTransfersQuery, never()).listTransfers(any(), any(), any(), any(), anyInt());
    }

    @ParameterizedTest(name = "limit {0}")
    @CsvSource({
        "-1, listTransfers.limit: must be greater than or equal to 1",
        "0, listTransfers.limit: must be greater than or equal to 1",
        "201, listTransfers.limit: must be less than or equal to 200"
    })
    void listTransfersRefusesALimitOutOfBounds(int limit, String detail) throws Exception {
        mockMvc.perform(get("/v1/transfers").with(token(CALLER_ID)).param("limit", String.valueOf(limit)))
                .andExpect(answeredAsProblem(400, "Bad Request", detail, "/v1/transfers", "MALFORMED_REQUEST"));

        verify(listTransfersQuery, never()).listTransfers(any(), any(), any(), any(), anyInt());
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 200})
    void listTransfersAcceptsTheBoundsOfTheLimit(int limit) throws Exception {
        when(listTransfersQuery.listTransfers(any(), any(), any(), any(), eq(limit)))
                .thenReturn(new ListTransfersQuery.Page(List.of(), null));

        mockMvc.perform(get("/v1/transfers").with(token(CALLER_ID)).param("limit", String.valueOf(limit)))
                .andExpect(status().isOk());
    }

    @Test
    void listTransfersAnswersTheUseCaseRefusalOfTheLimitAsMalformed() throws Exception {
        when(listTransfersQuery.listTransfers(any(), any(), any(), any(), eq(100)))
                .thenThrow(new TransferPageSizeOutOfBoundsException(100, 50));

        mockMvc.perform(get("/v1/transfers").with(token(CALLER_ID)).param("limit", "100"))
                .andExpect(answeredAsProblem(
                        400,
                        "Bad Request",
                        "limit must be between 1 and 50, was 100",
                        "/v1/transfers",
                        "MALFORMED_REQUEST"));
    }

    @Test
    void listTransfersRefusesAnUnknownDirection() throws Exception {
        mockMvc.perform(get("/v1/transfers").with(token(CALLER_ID)).param("direction", "foo"))
                .andExpect(answeredAsProblem(
                        400, "Bad Request", "malformed direction: foo", "/v1/transfers", "MALFORMED_REQUEST"));
        verify(listTransfersQuery, never()).listTransfers(any(), any(), any(), any(), anyInt());
    }

    @Test
    void getTransferUnknownIdReturns404WithTransferNotFoundCode() throws Exception {
        UUID transferId = UUID.randomUUID();
        when(getTransferQuery.getTransfer(transferId, CALLER_ID)).thenThrow(new TransferNotFoundException(transferId));

        mockMvc.perform(get("/v1/transfers/{id}", transferId).with(token(CALLER_ID)))
                .andExpect(answeredAsProblem(
                        404,
                        "Not Found",
                        "unknown transfer " + transferId,
                        "/v1/transfers/" + transferId,
                        "TRANSFER_NOT_FOUND"));
    }

    @Test
    void getTransferReturnsDetailWithSteps() throws Exception {
        UUID senderId = UUID.randomUUID();
        UUID recipientId = UUID.randomUUID();
        Transfer transfer = newTransfer(senderId, recipientId);
        when(getTransferQuery.getTransfer(transfer.getId(), CALLER_ID))
                .thenReturn(new GetTransferQuery.TransferWithSteps(transfer, List.of(), null));

        mockMvc.perform(get("/v1/transfers/{id}", transfer.getId()).with(token(CALLER_ID)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(transfer.getId().toString()));
    }

    @Test
    @DisplayName("The detail of a blocked transfer shows its confirmation deadline as an instant")
    void getTransferShowsTheConfirmationDeadline() throws Exception {
        Transfer transfer = newTransfer(CALLER_ID, UUID.randomUUID());
        when(getTransferQuery.getTransfer(transfer.getId(), CALLER_ID))
                .thenReturn(new GetTransferQuery.TransferWithSteps(
                        transfer, List.of(), Instant.parse("2026-11-01T10:02:00.123456Z")));

        mockMvc.perform(get("/v1/transfers/{id}", transfer.getId()).with(token(CALLER_ID)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.confirmationDeadline").value("2026-11-01T10:02:00.123456Z"));
    }

    @Test
    @DisplayName("The detail of a transfer with no confirmation deadline shows none")
    void getTransferShowsNoConfirmationDeadlineWhenThereIsNone() throws Exception {
        Transfer transfer = newTransfer(UUID.randomUUID(), CALLER_ID);
        when(getTransferQuery.getTransfer(transfer.getId(), CALLER_ID))
                .thenReturn(new GetTransferQuery.TransferWithSteps(transfer, List.of(), null));

        mockMvc.perform(get("/v1/transfers/{id}", transfer.getId()).with(token(CALLER_ID)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.confirmationDeadline").value(nullValue()));
    }

    @Test
    @DisplayName("The detail and the list give the sender and the recipient ids and no display name")
    void detailAndListGiveBothIdsAndNoDisplayName() throws Exception {
        UUID recipientId = UUID.randomUUID();
        Transfer transfer = newTransfer(CALLER_ID, recipientId);
        when(getTransferQuery.getTransfer(transfer.getId(), CALLER_ID))
                .thenReturn(new GetTransferQuery.TransferWithSteps(transfer, List.of(), null));
        when(listTransfersQuery.listTransfers(any(), any(), any(), any(), anyInt()))
                .thenReturn(new ListTransfersQuery.Page(List.of(transfer), null));

        String detail = mockMvc.perform(
                        get("/v1/transfers/{id}", transfer.getId()).with(token(CALLER_ID)))
                .andReturn()
                .getResponse()
                .getContentAsString();
        String list = mockMvc.perform(get("/v1/transfers").with(token(CALLER_ID)))
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertThat(JsonPath.<String>read(detail, "$.senderId")).isEqualTo(CALLER_ID.toString());
        assertThat(JsonPath.<String>read(detail, "$.recipientId")).isEqualTo(recipientId.toString());
        assertThat(JsonPath.<Map<String, Object>>read(detail, "$").keySet()).containsExactlyInAnyOrder(KEYS_OF_DETAIL);
        assertThat(JsonPath.<String>read(list, "$.items[0].senderId")).isEqualTo(CALLER_ID.toString());
        assertThat(JsonPath.<String>read(list, "$.items[0].recipientId")).isEqualTo(recipientId.toString());
        assertThat(JsonPath.<Map<String, Object>>read(list, "$.items[0]").keySet())
                .containsExactlyInAnyOrder(KEYS_OF_TRANSFER);
    }

    @ParameterizedTest
    @EnumSource(Party.class)
    @Tag("M3-S22")
    @DisplayName("A transfer never shows the outcome of its fraud screening")
    void transferNeverShowsItsFraudResult(Party party) throws Exception {
        UUID senderId = party == Party.SENDER ? CALLER_ID : UUID.randomUUID();
        UUID recipientId = party == Party.RECIPIENT ? CALLER_ID : UUID.randomUUID();
        Transfer flagged = newTransfer(senderId, recipientId);
        TransferSagaStep screen = new TransferSagaStep.Confirm.Opened(
                flagged.getId(),
                Instant.now(),
                Instant.now().plusSeconds(60),
                new BigDecimal("0.9"),
                List.of("NEW_RECIPIENT"));
        // The use case gives the steps to the sender only.
        when(getTransferQuery.getTransfer(flagged.getId(), CALLER_ID))
                .thenReturn(new GetTransferQuery.TransferWithSteps(
                        flagged, party == Party.SENDER ? List.of(screen) : List.of(), null));

        mockMvc.perform(get("/v1/transfers/{id}", flagged.getId()).with(token(CALLER_ID)))
                .andExpect(status().isOk())
                .andExpect(
                        party == Party.SENDER
                                ? jsonPath("$.steps[0].step").value("CONFIRM")
                                : jsonPath("$.steps").isEmpty())
                .andExpect(jsonPath("$.fraud").doesNotExist())
                .andExpect(jsonPath("$.steps[0].detail").doesNotExist())
                .andExpect(content().string(not(containsString("NEW_RECIPIENT"))))
                .andExpect(content().string(not(containsString("FLAGGED"))));
    }

    private enum Party {
        SENDER,
        RECIPIENT
    }

    static Stream<Arguments> unexpectedFailures() {
        return Stream.of(
                Arguments.of("an unexpected exception", new IllegalStateException("connection pool exhausted")),
                Arguments.of("a bare illegal argument", new IllegalArgumentException("bad value in a query")),
                Arguments.of(
                        "a server failure Spring answers itself",
                        new HttpMessageNotWritableException("cannot write the transfer")),
                Arguments.of(
                        "an error status Spring answers that no operation declares",
                        new ResponseStatusException(HttpStatus.CONFLICT, "state changed under the request")));
    }

    @ParameterizedTest(name = "{0} is answered as 500 without its message")
    @MethodSource("unexpectedFailures")
    void anUnexpectedFailureIsAnsweredAsAnInternalErrorWithoutItsMessage(String ignoredName, RuntimeException failure)
            throws Exception {
        UUID id = UUID.randomUUID();
        when(getTransferQuery.getTransfer(id, CALLER_ID)).thenThrow(failure);

        mockMvc.perform(get("/v1/transfers/{id}", id).with(token(CALLER_ID)))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(content().json("""
                                {"title": "Internal Server Error", "status": 500, "detail": "unexpected error",
                                 "instance": "/v1/transfers/%s", "code": "INTERNAL_ERROR"}""".formatted(id), JsonCompareMode.STRICT));
    }

    @Test
    void anUnexpectedFailureIsLoggedAtErrorWithTheRequest(CapturedOutput output) throws Exception {
        UUID id = UUID.randomUUID();
        when(getTransferQuery.getTransfer(id, CALLER_ID))
                .thenThrow(new IllegalStateException("connection pool exhausted"));

        mockMvc.perform(get("/v1/transfers/{id}", id).with(token(CALLER_ID)));

        Map<?, ?> line = output.getOut()
                .lines()
                .filter(text -> text.contains("\"message\":\"request failed unexpectedly\""))
                .map(text -> JSON.readValue(text, Map.class))
                .findFirst()
                .orElseThrow();
        assertThat(line.get("level")).isEqualTo("ERROR");
        assertThat(line.get("http.request.method")).isEqualTo("GET");
        assertThat(line.get("url.path")).isEqualTo("/v1/transfers/" + id);
        assertThat((String) line.get("stack_trace"))
                .startsWith("java.lang.IllegalStateException: connection pool exhausted");
    }

    static Stream<Arguments> requestsWithAMalformedTransferId() {
        return Stream.of(
                Arguments.of("the detail", get("/v1/transfers/{id}", "not-a-uuid"), "/v1/transfers/not-a-uuid"),
                Arguments.of(
                        "the confirmation",
                        post("/v1/transfers/{id}:confirm", "not-a-uuid")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(CONFIRM_BODY),
                        "/v1/transfers/not-a-uuid:confirm"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("requestsWithAMalformedTransferId")
    void aTransferIdThatIsNotAUuidIsAnsweredAsMalformed(
            String ignoredName, MockHttpServletRequestBuilder request, String path) throws Exception {
        mockMvc.perform(request.with(token(CALLER_ID)))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(content().json("""
                                {"title": "Bad Request", "status": 400,
                                 "detail": "Failed to convert 'id' with value: 'not-a-uuid'",
                                 "instance": "%s", "code": "MALFORMED_REQUEST"}""".formatted(path), JsonCompareMode.STRICT));
        verify(getTransferQuery, never()).getTransfer(any(), any());
        verify(confirmTransferUseCase, never()).confirmTransfer(any(), any(), any());
    }

    @Test
    void listTransfersWithACursorThisApiDidNotIssueIsAnsweredAsInvalidCursor() throws Exception {
        mockMvc.perform(get("/v1/transfers").with(token(CALLER_ID)).param("cursor", "not-a-cursor"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(content().json("""
                                {"title": "Bad Request", "status": 400, "detail": "malformed cursor",
                                 "instance": "/v1/transfers", "code": "INVALID_CURSOR"}""", JsonCompareMode.STRICT));
        verify(listTransfersQuery, never()).listTransfers(any(), any(), any(), any(), anyInt());
    }

    @Test
    void listTransfersWithAStatusTheContractDoesNotHaveIsAnsweredAsMalformed() throws Exception {
        mockMvc.perform(get("/v1/transfers").with(token(CALLER_ID)).param("status", "LOST"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(content().json("""
                                {"title": "Bad Request", "status": 400,
                                 "detail": "Failed to convert 'status' with value: 'LOST'",
                                 "instance": "/v1/transfers", "code": "MALFORMED_REQUEST"}""", JsonCompareMode.STRICT));
        verify(listTransfersQuery, never()).listTransfers(any(), any(), any(), any(), anyInt());
    }

    @Test
    void theConfirmationWrittenAsAVerbSegmentAnswers404() throws Exception {
        // Built by hand: the shared MockMvc fails on any path the contract does not have.
        MockMvc uncheckedMockMvc = MockMvcBuilders.webAppContextSetup(context)
                .apply(springSecurity())
                .build();

        uncheckedMockMvc
                .perform(post("/v1/transfers/{id}/confirm", UUID.randomUUID())
                        .with(token(CALLER_ID))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CONFIRM_BODY))
                .andExpect(status().isNotFound());

        verify(confirmTransferUseCase, never()).confirmTransfer(any(), any(), any());
    }

    @Test
    void anAnswerTheContractDoesNotDeclareFailsTheTest() {
        assertThatThrownBy(() -> mockMvc.perform(get("/v1/accounts").with(token(CALLER_ID))))
                .isInstanceOf(AssertionError.class)
                .hasMessageStartingWith("[answer of GET /v1/accounts against the contract]")
                .hasMessageContaining("validation.request.path.missing");
    }

    @TestConfiguration
    static class ContractCheck {

        @Bean
        MockMvcBuilderCustomizer everyAnswerMatchesTheContract() {
            return builder -> builder.alwaysExpect(TransferContractResponses.matchesTheContract());
        }
    }

    @TestConfiguration
    static class SyncExecutorConfig {
        @Bean("applicationTaskExecutor")
        Executor applicationTaskExecutor() {
            return new SyncTaskExecutor();
        }
    }
}
