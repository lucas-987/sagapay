package dev.treyer.sagapay.ledger.adapter.in.seed;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The shape of the Keycloak realm that Compose imports. Its users come from the sample manifest,
 * and the script test of {@code infra/scripts} ties the file to it.
 */
class KeycloakRealmFileTest {

    private static final Path REALM_FILE =
            Paths.get(System.getProperty("user.dir")).getParent().resolve("infra/keycloak/sagapay-realm.json");

    private static final Path ENV_EXAMPLE_FILE =
            Paths.get(System.getProperty("user.dir")).getParent().resolve("infra/keycloak.env.example");

    private static JsonNode realm() {
        return JsonMapper.builder().build().readTree(REALM_FILE);
    }

    @Test
    @DisplayName("Each realm user's password is a variable that the example env file declares")
    void eachRealmUsersPasswordIsAVariableThatTheExampleEnvFileDeclares() throws IOException {
        List<String> declared = Files.readAllLines(ENV_EXAMPLE_FILE).stream()
                .filter(line -> !line.startsWith("#") && line.contains("="))
                .map(line -> line.substring(0, line.indexOf('=')))
                .toList();

        List<String> passwords = realm().get("users")
                .valueStream()
                .map(user -> user.get("credentials").get(0).get("value").asString())
                .toList();

        assertThat(passwords).hasSize(5).allMatch(value -> value.matches("\\$\\{[A-Z_]+}"));
        assertThat(passwords)
                .extracting(value -> value.substring(2, value.length() - 1))
                .containsExactlyInAnyOrderElementsOf(declared);
    }

    @Test
    @DisplayName("The realm is named sagapay")
    void theRealmIsNamedSagapay() {
        assertThat(realm().get("realm").asString()).isEqualTo("sagapay");
    }

    @Test
    @DisplayName("Five failed logins lock an account for thirty minutes, never permanently")
    void fiveFailedLoginsLockAnAccountForThirtyMinutesNeverPermanently() {
        JsonNode realm = realm();

        assertThat(realm.get("bruteForceProtected").asBoolean()).isTrue();
        assertThat(realm.get("permanentLockout").asBoolean()).isFalse();
        assertThat(realm.get("failureFactor").asInt()).isEqualTo(5);
        assertThat(realm.get("waitIncrementSeconds").asInt()).isEqualTo(1800);
        assertThat(realm.get("maxFailureWaitSeconds").asInt()).isEqualTo(1800);
    }

    @Test
    @DisplayName("Failures are counted for twelve hours, and two quick ones lock nothing by themselves")
    void failuresAreCountedForTwelveHoursAndQuickOnesLockNothingByThemselves() {
        JsonNode realm = realm();

        assertThat(realm.get("maxDeltaTimeSeconds").asInt()).isEqualTo(43_200);
        assertThat(realm.get("quickLoginCheckMilliSeconds").asInt()).isZero();
    }

    private static JsonNode client(String clientId) {
        return realm().get("clients")
                .valueStream()
                .filter(client -> client.get("clientId").asString().equals(clientId))
                .findFirst()
                .orElseThrow();
    }

    private static JsonNode clientScope(String name) {
        return realm().get("clientScopes")
                .valueStream()
                .filter(scope -> scope.get("name").asString().equals(name))
                .findFirst()
                .orElseThrow();
    }

    private static List<String> strings(JsonNode array) {
        return array == null
                ? List.of()
                : array.valueStream().map(JsonNode::asString).toList();
    }

    @Test
    @DisplayName("The command-line client is public and allows the password grant")
    void theCommandLineClientIsPublicAndAllowsThePasswordGrant() {
        JsonNode client = client("sagapay-cli");

        assertThat(client.get("publicClient").asBoolean()).isTrue();
        assertThat(client.get("directAccessGrantsEnabled").asBoolean()).isTrue();
        assertThat(client.get("standardFlowEnabled").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("The command-line client maps the subject itself, whichever scopes the realm defines")
    void theCommandLineClientMapsTheSubjectItself() {
        assertThat(client("sagapay-cli")
                        .get("protocolMappers")
                        .valueStream()
                        .map(mapper -> mapper.get("protocolMapper").asString()))
                .containsExactly("oidc-sub-mapper");
    }

    @Test
    @DisplayName("The realm has the command-line, frontend and orchestrator clients, nothing else")
    void theRealmHasTheCommandLineFrontendAndOrchestratorClientsNothingElse() {
        assertThat(realm().get("clients")
                        .valueStream()
                        .map(client -> client.get("clientId").asString()))
                .containsExactlyInAnyOrder("sagapay-cli", "sagapay-frontend", "transfer-orchestrator");
    }

    @Test
    @DisplayName("The orchestrator's client is confidential, service-account only, authenticated by its certificate")
    void theOrchestratorsClientIsConfidentialServiceAccountOnly() {
        JsonNode client = client("transfer-orchestrator");

        assertThat(client.get("publicClient").asBoolean()).isFalse();
        assertThat(client.get("clientAuthenticatorType").asString()).isEqualTo("client-x509");
        assertThat(client.has("secret")).isFalse();
        assertThat(client.get("attributes").get("x509.subjectdn").asString()).isEqualTo("CN=transfer-orchestrator");
        assertThat(client.get("attributes")
                        .get("x509.allow.regex.pattern.comparison")
                        .asString())
                .isEqualTo("false");
        assertThat(client.get("serviceAccountsEnabled").asBoolean()).isTrue();
        assertThat(client.get("standardFlowEnabled").asBoolean()).isFalse();
        assertThat(client.get("implicitFlowEnabled").asBoolean()).isFalse();
        assertThat(client.get("directAccessGrantsEnabled").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("The orchestrator's access token is bound to the certificate it logged in with")
    void theOrchestratorsAccessTokenIsBoundToItsCertificate() {
        assertThat(client("transfer-orchestrator")
                        .get("attributes")
                        .get("tls.client.certificate.bound.access.tokens")
                        .asString())
                .isEqualTo("true");
    }

    @Test
    @DisplayName("The orchestrator's access token lives five minutes")
    void theOrchestratorsAccessTokenLivesFiveMinutes() {
        assertThat(client("transfer-orchestrator")
                        .get("attributes")
                        .get("access.token.lifespan")
                        .asString())
                .isEqualTo("300");
    }

    @Test
    @DisplayName("The ledger:write scope names the ledger as audience and shows in the token's scope")
    void theLedgerWriteScopeNamesTheLedgerAsAudienceAndShowsInTheTokensScope() {
        JsonNode scope = clientScope("ledger:write");
        assertThat(scope.get("protocol").asString()).isEqualTo("openid-connect");
        assertThat(scope.get("attributes").get("include.in.token.scope").asString())
                .isEqualTo("true");

        List<JsonNode> mappers = scope.get("protocolMappers").valueStream().toList();
        assertThat(mappers).hasSize(1);
        JsonNode config = mappers.get(0).get("config");
        assertThat(mappers.get(0).get("protocolMapper").asString()).isEqualTo("oidc-audience-mapper");
        assertThat(config.get("included.custom.audience").asString()).isEqualTo("ledger-accounts-service");
        assertThat(config.get("access.token.claim").asString()).isEqualTo("true");
    }

    @Test
    @DisplayName("The ledger:write scope is assigned to the orchestrator's client and to no other client")
    void theLedgerWriteScopeIsAssignedToTheOrchestratorsClientOnly() {
        assertThat(strings(client("transfer-orchestrator").get("defaultClientScopes")))
                .containsExactly("ledger:write");
        assertThat(strings(client("transfer-orchestrator").get("optionalClientScopes")))
                .isEmpty();
        assertThat(strings(client("sagapay-cli").get("defaultClientScopes"))).doesNotContain("ledger:write");
        assertThat(strings(client("sagapay-cli").get("optionalClientScopes"))).doesNotContain("ledger:write");
        assertThat(strings(realm().get("defaultDefaultClientScopes"))).doesNotContain("ledger:write");
        assertThat(strings(realm().get("optionalDefaultClientScopes"))).doesNotContain("ledger:write");
    }

    @Test
    @DisplayName("The frontend client is public, standard flow only")
    void theFrontendClientIsPublicStandardFlowOnly() {
        JsonNode client = client("sagapay-frontend");

        assertThat(client.get("publicClient").asBoolean()).isTrue();
        assertThat(client.get("standardFlowEnabled").asBoolean()).isTrue();
        assertThat(client.get("implicitFlowEnabled").asBoolean()).isFalse();
        assertThat(client.get("directAccessGrantsEnabled").asBoolean()).isFalse();
        assertThat(client.get("serviceAccountsEnabled").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("The frontend client requires PKCE with the S256 method")
    void theFrontendClientRequiresPkceS256() {
        assertThat(client("sagapay-frontend")
                        .get("attributes")
                        .get("pkce.code.challenge.method")
                        .asString())
                .isEqualTo("S256");
    }

    @Test
    @DisplayName("The frontend client registers the exact callback, logout and origin of the built SPA and Vite")
    void theFrontendClientRegistersTheExactUrisOfTheBuiltSpaAndVite() {
        JsonNode client = client("sagapay-frontend");

        assertThat(strings(client.get("redirectUris")))
                .containsExactly("http://localhost:8088/auth/callback", "http://localhost:5173/auth/callback");
        assertThat(client.get("attributes").get("post.logout.redirect.uris").asString())
                .isEqualTo("http://localhost:8088/##http://localhost:5173/");
        assertThat(strings(client.get("webOrigins"))).containsExactly("http://localhost:8088", "http://localhost:5173");
    }

    @Test
    @DisplayName("The frontend client maps the subject itself and holds no ledger scope")
    void theFrontendClientMapsTheSubjectItselfAndHoldsNoLedgerScope() {
        JsonNode client = client("sagapay-frontend");

        assertThat(client.get("protocolMappers")
                        .valueStream()
                        .map(mapper -> mapper.get("protocolMapper").asString()))
                .containsExactly("oidc-sub-mapper");
        assertThat(strings(client.get("defaultClientScopes"))).doesNotContain("ledger:write");
        assertThat(strings(client.get("optionalClientScopes"))).doesNotContain("ledger:write");
    }

    @Test
    @DisplayName("The frontend client can request the profile scope, which puts the full name in the ID token")
    void theFrontendClientCanRequestTheProfileScopeThatCarriesTheFullName() {
        assertThat(strings(client("sagapay-frontend").get("optionalClientScopes")))
                .containsExactly("profile");

        JsonNode scope = clientScope("profile");
        assertThat(scope.get("protocol").asString()).isEqualTo("openid-connect");
        List<JsonNode> mappers = scope.get("protocolMappers").valueStream().toList();
        assertThat(mappers).hasSize(1);
        JsonNode mapper = mappers.get(0);
        assertThat(mapper.get("protocolMapper").asString()).isEqualTo("oidc-full-name-mapper");
        assertThat(mapper.get("config").get("id.token.claim").asString()).isEqualTo("true");
        assertThat(mapper.get("config").get("access.token.claim").asString()).isEqualTo("false");
    }
}
