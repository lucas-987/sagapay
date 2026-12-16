package dev.treyer.sagapay.buildrules;

import net.sourceforge.pmd.PMDConfiguration;
import net.sourceforge.pmd.PmdAnalysis;
import net.sourceforge.pmd.lang.LanguageRegistry;
import net.sourceforge.pmd.lang.document.FileId;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** A rule that stops matching would otherwise leave the build green. */
class PmdNamingRulesTest {

    private static List<String> brokenRules(String path, String source) {
        PMDConfiguration configuration = new PMDConfiguration();
        configuration.setDefaultLanguageVersion(
                LanguageRegistry.PMD.getLanguageById("java").getVersion("21"));
        configuration.addRuleSet("../config/pmd/naming.xml");
        configuration.setIgnoreIncrementalAnalysis(true);
        try (PmdAnalysis analysis = PmdAnalysis.create(configuration)) {
            analysis.files().addSourceFile(FileId.fromPathLikeString(path), source);
            var report = analysis.performAnalysisAndCollectReport();
            assertThat(report.getProcessingErrors()).isEmpty();
            assertThat(report.getConfigurationErrors()).isEmpty();
            return report.getViolations().stream()
                    .map(violation -> violation.getRule().getName())
                    .toList();
        }
    }

    @ParameterizedTest(name = "{1}")
    @CsvSource(delimiter = '|', textBlock = """
            VagueMethodName   | class Account { void handle() {} }
            VagueMethodName   | class Account { void processPosting() {} }
            VagueMethodName   | class Account { void prepare_posting() {} }
            VagueMethodName   | class Account { void manage() {} }
            VagueMethodName   | class Account { void checkFunds() {} }
            VagueMethodName   | class Account { void doPosting() {} }
            VagueMethodName   | class Account { void performPosting() {} }
            VagueTypeName     | class AccountManager {}
            VagueTypeName     | class AccountHelper {}
            VagueTypeName     | class AccountUtils {}
            VagueTypeName     | interface AccountInfo {}
            VagueTypeName     | record AccountData(String owner) {}
            VagueTypeName     | enum CommonAccountKind { CURRENT }
            VagueTypeName     | class AccountItem {}
            VagueTypeName     | @interface AccountObject {}
            VagueTypeName     | class AccountHelpers {}
            VagueTypeName     | class AccountUtil {}
            VagueTypeName     | class AccountUtility {}
            VagueTypeName     | class AccountStuff {}
            VagueTypeName     | class AccountThing {}
            VagueTypeName     | class AccountMisc {}
            VagueTypeName     | class AccountTmp {}
            LinguisticNaming  | class Account { int isOpen() { return 0; } }
            LinguisticNaming  | class Account { void getOwner() {} }
            LinguisticNaming  | class Account { int setOwner(String owner) { return 0; } }
            LinguisticNaming  | class Account { void toOwner() {} }
            """)
    void refusesAName(String rule, String source) {
        assertThat(brokenRules("src/main/java/Probe.java", source)).containsExactly(rule);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', textBlock = """
            class Account { void documentPosting() {} void checkoutFunds() {} }
            class Account implements Runnable { @Override public void run() {} @Override public void handle() {} }
            record TransferBlockedData(String id) {}
            class AccountDatabase {}
            class Metadata {}
            class Nothing {}
            """)
    void acceptsAName(String source) {
        assertThat(brokenRules("src/main/java/Probe.java", source)).isEmpty();
    }

    @ParameterizedTest
    @CsvSource("interface AccountJpaRepository { int setOwner(String owner); }")
    void leavesSpringDataRepositoriesAlone(String source) {
        assertThat(brokenRules("src/main/java/AccountJpaRepository.java", source))
                .isEmpty();
    }

    @ParameterizedTest
    @CsvSource("class AccountManager { void handle() {} }")
    void leavesTestCodeAlone(String source) {
        assertThat(brokenRules("src/test/java/Probe.java", source)).isEmpty();
    }
}
