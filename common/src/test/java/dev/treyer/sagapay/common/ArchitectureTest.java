package dev.treyer.sagapay.common;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import dev.treyer.sagapay.buildrules.naming.NamingRules;
import dev.treyer.sagapay.buildrules.naming.Vocabulary;

import java.nio.file.Path;

@AnalyzeClasses(packages = "dev.treyer.sagapay.common", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule namesFollowTheDomain =
            NamingRules.namesFollowTheDomain("dev.treyer.sagapay.common", Vocabulary.readShared(Path.of("")));
}
