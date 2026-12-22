package dev.treyer.sagapay.ledger.adapter.in.seed;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The sample manifest is the local stack's: the twenty accounts it always seeded. */
class SampleManifestTest {

    private static final Path SAMPLE_MANIFEST =
            Paths.get(System.getProperty("user.dir")).getParent().resolve("infra/seed/sample-manifest.json");

    private static SeedIdentity account(
            String number, String handle, String name, String currency, String balance, boolean login) {
        return new SeedIdentity("00000000-0000-4000-a000-0000000000" + number, handle, name, currency, balance, login);
    }

    @Test
    @DisplayName("The sample manifest holds the twenty sample accounts, five of which log in")
    void theSampleManifestHoldsTheTwentySampleAccounts() {
        assertThat(SeedManifestReader.read(SAMPLE_MANIFEST))
                .isEqualTo(List.of(
                        account("01", "alice", "Alice Martin", "EUR", "0.00", false),
                        account("02", "bob", "Bob Dupont", "EUR", "4.50", false),
                        account("03", "chloe", "Chloé Bernard", "EUR", "12.00", false),
                        account("04", "david", "David Petit", "EUR", "87.30", false),
                        account("05", "emma", "Emma Robert", "EUR", "250.00", false),
                        account("06", "piotr", "Piotr Kowalski", "EUR", "640.75", false),
                        account("07", "gina", "Gina Rossi", "EUR", "1200.00", true),
                        account("08", "hugo", "Hugo Leroy", "EUR", "3400.00", true),
                        account("09", "ines", "Inès Moreau", "EUR", "8900.00", true),
                        account("10", "julien", "Julien Simon", "EUR", "15000.00", true),
                        account("11", "wojciech", "Wojciech Nowak", "EUR", "42000.00", false),
                        account("12", "lina", "Lina Fontaine", "EUR", "99999.99", false),
                        account("13", "marco", "Marco Bianchi", "EUR", "150000.00", true),
                        account("14", "nora", "Nora Faure", "EUR", "0.05", false),
                        account("15", "tomasz", "Tomasz Zieliński", "EUR", "310.20", false),
                        account("16", "priya", "Priya Nair", "USD", "500.00", false),
                        account("17", "quentin", "Quentin Roy", "USD", "27500.00", false),
                        account("18", "rosa", "Rosa Alvarez", "USD", "0.00", false),
                        account("19", "krzysztof", "Krzysztof Wiśniewski", "GBP", "1800.00", false),
                        account("20", "tara", "Tara Wilson", "GBP", "64200.00", false)));
    }
}
