package dev.treyer.sagapay.ledger.adapter.in.seed;

import dev.treyer.sagapay.ledger.application.LogFields;
import dev.treyer.sagapay.ledger.application.port.in.AccountHandleTakenException;
import dev.treyer.sagapay.ledger.application.port.in.AccountRegistration;
import dev.treyer.sagapay.ledger.application.port.in.RegisterAccountUseCase;
import dev.treyer.sagapay.ledger.config.SeedProperties;
import dev.treyer.sagapay.ledger.domain.Account;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static net.logstash.logback.argument.StructuredArguments.kv;

/**
 * Creates the accounts of a manifest for local runs and load runs. A profile-gated bean rather
 * than a seed endpoint: outside the {@code local} profile it does not exist at all, so nothing is
 * reachable over the network.
 */
@Component
@Profile("local")
@EnableConfigurationProperties(SeedProperties.class)
class LocalAccountSeeder implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(LocalAccountSeeder.class);
    private static final String SEED_MANIFEST_PATH_LOG_FIELD = "seed.manifest.path";

    private final RegisterAccountUseCase registerAccountUseCase;
    private final Path manifestPath;

    LocalAccountSeeder(RegisterAccountUseCase registerAccountUseCase, SeedProperties properties) {
        this.registerAccountUseCase = registerAccountUseCase;
        this.manifestPath = Path.of(properties.manifestPath());
    }

    @Override
    public void run(String... args) {
        List<SeedIdentity> identities = SeedManifestReader.read(manifestPath);
        log.info(
                "seeding accounts",
                kv(SEED_MANIFEST_PATH_LOG_FIELD, manifestPath.toString()),
                kv(LogFields.SEEDED_ACCOUNT_COUNT, identities.size()));
        for (SeedIdentity identity : identities) {
            Account account = new Account(
                    UUID.fromString(identity.id()),
                    identity.handle(),
                    identity.displayName(),
                    identity.currency(),
                    new BigDecimal(identity.openingBalance()));
            // The local database survives restarts, so an account seeded before is left as it is.
            if (register(account) == AccountRegistration.ALREADY_REGISTERED) {
                log.info("seed account already present, skipped", kv(LogFields.ACCOUNT_HANDLE, identity.handle()));
                continue;
            }
            log.info(
                    "seed account created",
                    kv(LogFields.ACCOUNT_ID, account.getId()),
                    kv(LogFields.ACCOUNT_HANDLE, account.getHandle()));
        }
    }

    // A volume seeded from another manifest would give the realm's users ids that no account has.
    private AccountRegistration register(Account account) {
        try {
            return registerAccountUseCase.registerAccount(account);
        } catch (AccountHandleTakenException e) {
            throw new SeedManifestException(
                    "seed manifest " + manifestPath + ": the account " + e.getHandle() + " exists with id "
                            + e.getRegisteredId() + " but the manifest gives " + account.getId()
                            + "; reset the local database or fix the manifest",
                    e);
        }
    }
}
