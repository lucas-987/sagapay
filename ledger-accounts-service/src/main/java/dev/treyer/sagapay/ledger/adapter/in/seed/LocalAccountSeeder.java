package dev.treyer.sagapay.ledger.adapter.in.seed;

import dev.treyer.sagapay.ledger.application.port.out.AccountStorePort;
import dev.treyer.sagapay.ledger.config.SeedIdentity;
import dev.treyer.sagapay.ledger.config.SeedManifestException;
import dev.treyer.sagapay.ledger.config.SeedManifestReader;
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
import java.util.Optional;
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

    private final AccountStorePort accountStore;
    private final Path manifestPath;

    LocalAccountSeeder(AccountStorePort accountStore, SeedProperties properties) {
        this.accountStore = accountStore;
        this.manifestPath = Path.of(properties.manifestPath());
    }

    @Override
    public void run(String... args) {
        List<SeedIdentity> identities = SeedManifestReader.read(manifestPath);
        log.info(
                "seeding accounts",
                kv("seed.manifest.path", manifestPath.toString()),
                kv("seed.accounts.count", identities.size()));
        for (SeedIdentity identity : identities) {
            // The local database survives restarts and handle is unique:
            // re-inserting would make startup fail.
            Optional<Account> present = accountStore.lookupByHandle(identity.handle());
            if (present.isPresent()) {
                requireSameId(identity, present.get());
                log.info("seed account already present, skipped", kv("account.handle", identity.handle()));
                continue;
            }
            Account account = accountStore.register(new Account(
                    UUID.fromString(identity.id()),
                    identity.handle(),
                    identity.displayName(),
                    identity.currency(),
                    new BigDecimal(identity.openingBalance())));
            log.info(
                    "seed account created",
                    kv("account.id", account.getId()),
                    kv("account.handle", account.getHandle()));
        }
    }

    // A volume seeded from another manifest would give the realm's users ids that no account has.
    private void requireSameId(SeedIdentity identity, Account present) {
        if (!present.getId().equals(UUID.fromString(identity.id()))) {
            throw new SeedManifestException(
                    "seed manifest " + manifestPath + ": the account " + identity.handle() + " exists with id "
                            + present.getId() + " but the manifest gives " + identity.id()
                            + "; reset the local database or fix the manifest");
        }
    }
}
