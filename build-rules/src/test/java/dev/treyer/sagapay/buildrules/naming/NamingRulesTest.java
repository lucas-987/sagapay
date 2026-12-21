package dev.treyer.sagapay.buildrules.naming;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/** Each fixture breaks one rule or none; the rule judges one of them at a time. */
class NamingRulesTest {

    private static final String BASE_PACKAGE = "dev.treyer.sagapay.buildrules.fixtures";

    private static final Vocabulary VOCABULARY = new Vocabulary(
            List.of("Account", "Posting", "Funds", "Money", "Currency"),
            List.of("reserve", "post", "register", "expire"),
            List.of("get", "find", "list", "lookup", "compute"),
            List.of("is", "has", "can", "should", "try"),
            List.of("require"),
            List.of("save"),
            List.of("newInstance", "from*"),
            List.of("toString", "toPlainString", "toSettings"),
            List.of("Flagged", "Posted"),
            List.of("outbox"));

    private static final JavaClasses FIXTURES = new ClassFileImporter().importPackages(BASE_PACKAGE);

    private static final String NO_TERM = ": starts with no business term";
    private static final String NO_VERB = ": starts with no verb of its service";
    private static final String NOT_A_FACTORY_NAME = ": creates its own type without a factory name";
    private static final String NOT_AN_EXCEPTION_NAME = ": is not named <Term><Condition>Exception";
    private static final String PREDICATE_NOT_BOOLEAN = ": starts with a predicate verb without returning boolean";
    private static final String BOOLEAN_NOT_PREDICATE = ": returns boolean without a predicate verb";
    private static final String UNNAMED_CONVERSION = ": converts without naming its source";
    private static final String WRONG_SOURCE = ": does not name its source";
    private static final String DERIVED_QUERY = ": names a derived query or a lock";
    private static final String NOT_A_JOB =
            ": is not a <Subject><Action>Job of adapter.in.scheduler or adapter.out.outbox";
    private static final String NOT_ITS_PORT = ": is not named, in the singular or plural, after its port: ";
    private static final String NOT_A_PORT_NAME =
            ": is not named <Subject><Role>Port, nor <Verb><Subject>Port with a single operation";

    private static final String NOT_AN_RPC_NAME = ": is not named like an RPC of its service";

    static Stream<Arguments> fixtures() {
        return Stream.of(
                passes("domain.Account"),
                passes("domain.Posting"),
                passes("domain.Money"),
                passes("domain.PostingPage"),
                breaks("domain.Widget", "domain.Widget" + NO_TERM),
                breaks("domain.AccountJsonView", "domain.AccountJsonView: holds the technology word Json"),
                breaks(
                        "domain.AccountEntity",
                        "domain.AccountEntity: holds the technology word Entity",
                        "domain.AccountEntity.Dto: holds the technology word Dto"),
                passes("domain.AccountClosedException"),
                breaks("domain.InvalidAccountException", "domain.InvalidAccountException" + NOT_AN_EXCEPTION_NAME),
                breaks("domain.AccountException", "domain.AccountException" + NOT_AN_EXCEPTION_NAME),
                breaks(
                        "domain.AccountVerbs",
                        "domain.AccountVerbs.widen()" + NO_VERB,
                        "domain.AccountVerbs.tryWiden()" + PREDICATE_NOT_BOOLEAN,
                        "domain.AccountVerbs.tryWiden(): tries no command verb of its service"),
                breaks(
                        "domain.AccountWords",
                        "domain.AccountWords.reserveJson(): holds the technology word Json",
                        "domain.AccountWords.reserveSweep(): holds the blacklisted word Sweep",
                        "domain.AccountWords.save()" + NO_VERB),
                breaks(
                        "domain.AccountPredicates",
                        "domain.AccountPredicates.reserve()" + BOOLEAN_NOT_PREDICATE,
                        "domain.AccountPredicates.isReserved()" + PREDICATE_NOT_BOOLEAN,
                        "domain.AccountPredicates.hasPostings()" + PREDICATE_NOT_BOOLEAN),
                breaks(
                        "domain.AccountQueries",
                        "domain.AccountQueries.findAccount(): finds without returning an Optional",
                        "domain.AccountQueries.getAccount(): gets an Optional, which is what a find returns",
                        "domain.AccountQueries.listAccounts(): lists without returning a collection or a page"),
                breaks("domain.AccountOf", "domain.AccountOf.of(String)" + NOT_A_FACTORY_NAME),
                breaks("domain.AccountOfOwner", "domain.AccountOfOwner.ofOwner(String)" + NOT_A_FACTORY_NAME),
                breaks("domain.AccountFactory", "domain.AccountFactory.newInstance(Posting)" + NO_VERB),
                breaks(
                        "domain.AccountListFactory",
                        "domain.AccountListFactory.newInstance(List)" + NO_VERB,
                        "domain.AccountListFactory.fromOwners(List)" + WRONG_SOURCE),
                passes("domain.AccountOwnFactory"),
                breaks("domain.AccountOtherFactory", "domain.AccountOtherFactory.newInstance(String)" + NO_VERB),
                breaks("domain.AccountInstanceFactory", "domain.AccountInstanceFactory.newInstance()" + NO_VERB),
                breaks(
                        "domain.AccountConversions",
                        "domain.AccountConversions.fromOwner(Posting)" + WRONG_SOURCE,
                        "domain.AccountConversions.toPlainString(Posting)" + UNNAMED_CONVERSION,
                        "domain.AccountConversions.toOwner()" + UNNAMED_CONVERSION,
                        "domain.AccountConversions.toSettings()" + UNNAMED_CONVERSION),
                passes("application.port.in.ReserveFundsUseCase"),
                passes("application.port.in.PostPostingUseCase"),
                passes("application.port.in.GetAccountQuery"),
                breaks(
                        "application.port.in.MoneyReserver",
                        "application.port.in.MoneyReserver: is not named <Subject>Service"),
                breaks(
                        "application.port.in.ReserveAccountUseCase",
                        "application.port.in.ReserveAccountUseCase: does not declare exactly one method"),
                breaks(
                        "application.port.in.RegisterAccountUseCase",
                        "application.port.in.RegisterAccountUseCase.register():"
                                + " is not named like its interface, registerAccount"),
                breaks(
                        "application.port.in.GetAccountUseCase",
                        "application.port.in.GetAccountUseCase: starts with no command verb of its service"),
                breaks(
                        "application.port.in.RegisterAccountQuery",
                        "application.port.in.RegisterAccountQuery: starts with no reading verb"),
                breaks(
                        "application.port.in.PostWidgetUseCase",
                        "application.port.in.PostWidgetUseCase: acts on no business term"),
                breaks(
                        "application.port.in.AccountReader",
                        "application.port.in.AccountReader: is neither a ...UseCase nor a ...Query"),
                passes("application.port.in.AccountMissingException"),
                breaks(
                        "application.port.in.MissingAccountException",
                        "application.port.in.MissingAccountException" + NOT_AN_EXCEPTION_NAME),
                passes("application.port.out.AccountStorePort"),
                breaks(
                        "application.port.out.PostingStorePort",
                        "application.port.out.PostingStorePort.findById(String)" + DERIVED_QUERY,
                        "application.port.out.PostingStorePort.findForUpdate(String)" + DERIVED_QUERY,
                        "application.port.out.PostingStorePort.listByOwnerAndStatus(String)" + DERIVED_QUERY,
                        "application.port.out.PostingStorePort.insertPosting(String)" + NO_VERB,
                        "application.port.out.PostingStorePort.getByOwner(String)" + DERIVED_QUERY,
                        "application.port.out.PostingStorePort.readByOwner(String)" + DERIVED_QUERY,
                        "application.port.out.PostingStorePort.readByOwner(String)" + NO_VERB,
                        "application.port.out.PostingStorePort.queryByOwner(String)" + DERIVED_QUERY,
                        "application.port.out.PostingStorePort.queryByOwner(String)" + NO_VERB,
                        "application.port.out.PostingStorePort.countByOwner(String)" + DERIVED_QUERY,
                        "application.port.out.PostingStorePort.countByOwner(String)" + NO_VERB,
                        "application.port.out.PostingStorePort.existsByOwner(String)" + DERIVED_QUERY,
                        "application.port.out.PostingStorePort.existsByOwner(String)" + NO_VERB),
                breaks("application.port.out.AccountChange", "application.port.out.AccountChange.save()" + NO_VERB),
                breaks("application.port.out.AccountSnapshot", "application.port.out.AccountSnapshot.save()" + NO_VERB),
                breaks(
                        "application.port.in.SaveAccountUseCase",
                        "application.port.in.SaveAccountUseCase: starts with no command verb of its service",
                        "application.port.in.SaveAccountUseCase.saveAccount()" + NO_VERB),
                breaks("application.port.out.PostingStore", "application.port.out.PostingStore" + NOT_A_PORT_NAME),
                passes("application.port.out.FundsReservationPort"),
                passes("application.port.out.ReserveFundsPort"),
                passes("application.port.out.FindAccountPort"),
                breaksAsAPortName("AccountPort"),
                breaksAsAPortName("AccountFundsPort"),
                breaksAsAPortName("WidgetStorePort"),
                breaksAsAPortName("ReserveAccountFundsPort"),
                breaksAsAPortName("LoadAccountPort"),
                breaksAsAPortName("ReserveWidgetPort"),
                passes("application.port.out.OutgoingAccountEventPublishingPort"),
                breaksAsAPortName("OutgoingAccountEventPort"),
                breaksAsAPortName("OutgoingFundsEventPublishingPort"),
                breaksAsAPortName("HasAccountPort"),
                breaksAsAPortName("RequireAccountPort"),
                passes("application.port.out.RegisterPostingPort"),
                passes("application.port.out.RegisterAccountPort"),
                breaksAsAPortName("ExpireAccountPort"),
                breaksAsAPortName("RegisterMoneyPort"),
                passes("application.port.out.ExpireMoneyPort"),
                passes("application.service.AccountService"),
                passes("application.service.ReservationSettings"),
                passes("application.service.AccountFieldsAfterPorts"),
                passes("application.service.AccountFieldsOfOtherTypes"),
                passes("application.service.AccountCaptures"),
                breaks(
                        "adapter.in.rest.AccountHolder",
                        "adapter.in.rest.AccountHolder.accounts" + NOT_ITS_PORT + "accountStore"),
                breaks(
                        "application.service.AccountFieldsNamedFreely",
                        "application.service.AccountFieldsNamedFreely.accounts" + NOT_ITS_PORT + "accountStore",
                        "application.service.AccountFieldsNamedFreely.accountStorePort" + NOT_ITS_PORT + "accountStore",
                        "application.service.AccountFieldsNamedFreely.history" + NOT_ITS_PORT + "accountHistory"),
                breaks(
                        "application.service.AccountHoldings",
                        "application.service.AccountHoldings.store" + NOT_ITS_PORT + "accountStore"),
                breaks(
                        "application.service.FundsReserver",
                        "application.service.FundsReserver: is not named <Subject>Service"),
                breaks("application.service.PostingService", "application.service.PostingService.widen()" + NO_VERB),
                passes("adapter.in.rest.AccountController"),
                passes("adapter.in.rest.Overrides"),
                passes("adapter.in.rest.AccountAnswer"),
                breaks(
                        "adapter.in.rest.AccountProblem",
                        "adapter.in.rest.AccountProblem.of(Account)" + NOT_A_FACTORY_NAME),
                breaks(
                        "adapter.in.rest.AccountRestAdapter",
                        "adapter.in.rest.AccountRestAdapter: is not named <Subject>Controller"),
                breaks(
                        "adapter.in.rest.Conversions",
                        "adapter.in.rest.Conversions.toRestAccount(Account)" + UNNAMED_CONVERSION,
                        "adapter.in.rest.Conversions.toPlainString(Account)" + UNNAMED_CONVERSION,
                        "adapter.in.rest.Conversions.problemFromAccount(RuntimeException)" + WRONG_SOURCE,
                        "adapter.in.rest.Conversions.accountFrom(Account)" + WRONG_SOURCE),
                breaks(
                        "adapter.in.rest.NamesakeConversions",
                        "adapter.in.rest.NamesakeConversions.accountFromOtherAccount(Account)" + WRONG_SOURCE,
                        "adapter.in.rest.NamesakeConversions.textFromRestAccount(Account)" + WRONG_SOURCE,
                        "adapter.in.rest.NamesakeConversions.statusFromUnexpectedException(RuntimeException)"
                                + WRONG_SOURCE),
                breaks("adapter.in.rest.Predicates", "adapter.in.rest.Predicates.matches()" + BOOLEAN_NOT_PREDICATE),
                breaks(
                        "adapter.in.rest.VagueSweep",
                        "adapter.in.rest.VagueSweep: holds the blacklisted word Sweep",
                        "adapter.in.rest.VagueSweep.sweepAccounts(): holds the blacklisted word sweep"),
                passes("adapter.in.grpc.AccountGrpcAdapter"),
                breaks(
                        "adapter.in.grpc.AccountRpcService",
                        "adapter.in.grpc.AccountRpcService: is not named <Subject>GrpcAdapter"),
                passes("adapter.in.scheduler.AccountExpiryJob"),
                breaks("adapter.in.scheduler.AccountExpiry", "adapter.in.scheduler.AccountExpiry" + NOT_A_JOB),
                breaks(
                        "adapter.in.scheduler.AccountSweeper",
                        "adapter.in.scheduler.AccountSweeper: holds the blacklisted word Sweeper",
                        "adapter.in.scheduler.AccountSweeper" + NOT_A_JOB),
                passes("adapter.in.kafka.AccountListener"),
                breaks(
                        "adapter.in.kafka.AccountConsumer",
                        "adapter.in.kafka.AccountConsumer: is not a <Subject>Listener of adapter.in.kafka"),
                passes("adapter.in.seed.AccountSeeder"),
                breaks("adapter.in.seed.AccountLoader", "adapter.in.seed.AccountLoader: is not named <Subject>Seeder"),
                passes("adapter.in.seed.AccountManifestReader"),
                passes("adapter.out.persistence.postgres.AccountPostgresAdapter"),
                passes("adapter.out.persistence.postgres.AccountJpaRepository"),
                passes("adapter.out.persistence.postgres.PostingPostgresRepository"),
                breaks(
                        "adapter.out.persistence.postgres.AccountRepository",
                        "adapter.out.persistence.postgres.AccountRepository: is not named <Subject>JpaRepository"),
                breaks(
                        "adapter.out.persistence.postgres.PostingJdbcRepository",
                        "adapter.out.persistence.postgres.PostingJdbcRepository:"
                                + " is not named <Subject>PostgresRepository"),
                breaks(
                        "adapter.out.persistence.postgres.AccountSqlAdapter",
                        "adapter.out.persistence.postgres.AccountSqlAdapter: is not named <Subject>PostgresAdapter"),
                breaks(
                        "adapter.out.persistence.AccountPersistenceAdapter",
                        "adapter.out.persistence.AccountPersistenceAdapter:"
                                + " implements an outbound port outside adapter.out.<role>.<technology>"),
                breaks(
                        "adapter.out.persistence.StrayController",
                        "adapter.out.persistence.StrayController: serves requests outside adapter.in.<channel>"),
                breaks(
                        "adapter.out.persistence.AccountCleanupJob",
                        "adapter.out.persistence.AccountCleanupJob" + NOT_A_JOB),
                breaks(
                        "adapter.out.persistence.StrayListener",
                        "adapter.out.persistence.StrayListener: is not a <Subject>Listener of adapter.in.kafka"),
                passes("config.AccountConfig"),
                passes("config.AccountProperties"),
                passes("config.AccountSettings"),
                breaks("config.AccountWiring", "config.AccountWiring: is not named <Subject>Config"),
                breaks("config.PostingSettings", "config.PostingSettings: is not named <Subject>Properties"),
                passes("api.SweeperJsonDto"),
                passes("model.SweeperJsonDto"),
                passes("v1.SweeperJsonDto"),
                breaks("AccountSweep", "AccountSweep: holds the blacklisted word Sweep"),
                passes("domain.package-info"),
                passes("domain.AccountsSummary"),
                passes("domain.MoneysSummary"),
                breaks("domain.AccountDebits", "domain.AccountDebits.debitFromAccount(Account)" + NO_VERB),
                breaks("domain.AccountJSONView", "domain.AccountJSONView: holds the technology word JSON"),
                breaks("domain.AccountStreams", "domain.AccountStreams.reserveSSE(): holds the technology word SSE"),
                breaks(
                        "adapter.in.rest.OverloadedOverrides",
                        "adapter.in.rest.OverloadedOverrides.convert(Integer)" + BOOLEAN_NOT_PREDICATE,
                        "adapter.in.rest.OverloadedOverrides.convert(String, Integer)" + BOOLEAN_NOT_PREDICATE),
                breaks(
                        "application.port.in.ExpireAccountUseCase",
                        "application.port.in.ExpireAccountUseCase: does not declare exactly one method"),
                breaks(
                        "adapter.out.persistence.StrayJpaRepository",
                        "adapter.out.persistence.StrayJpaRepository:"
                                + " is a Spring Data repository outside adapter.out.<role>.<technology>"),
                passes("domain.CurrenciesBalance"),
                passes("domain.AccountRouting"),
                passes("application.port.in.AccountCommand"),
                passes("application.port.out.AccountDraft"),
                breaks("domain.Accounting", "domain.Accounting" + NO_TERM),
                breaks("domain.AccountFailure", "domain.AccountFailure" + NOT_AN_EXCEPTION_NAME),
                breaks(
                        "domain.AccountKind",
                        "domain.AccountKind.widen()" + NOT_A_FACTORY_NAME,
                        "domain.AccountKind.narrow()" + NO_VERB),
                breaks("domain.AccountHiddenFactory", "domain.AccountHiddenFactory.of(String)" + NOT_A_FACTORY_NAME),
                breaks(
                        "application.service.PostingStorageService",
                        "application.service.PostingStorageService:"
                                + " implements an outbound port outside adapter.out.<role>.<technology>"),
                breaks("domain.AccountRunnable", "domain.AccountRunnable.run(String)" + NO_VERB),
                breaks(
                        "domain.AccountWrappers",
                        "domain.AccountWrappers.reserve()" + BOOLEAN_NOT_PREDICATE,
                        "domain.AccountWrappers.fromage()" + NOT_A_FACTORY_NAME,
                        "domain.AccountWrappers.newInstance(Posting[])" + NO_VERB),
                breaks(
                        "adapter.in.UnchanneledController",
                        "adapter.in.UnchanneledController: serves requests outside adapter.in.<channel>"),
                breaks("adapter.in.kafka.AccountExpiryJob", "adapter.in.kafka.AccountExpiryJob" + NOT_A_JOB),
                passes("adapter.out.outbox.AccountRelayJob"),
                breaks("adapter.out.outbox.AccountRelay", "adapter.out.outbox.AccountRelay" + NOT_A_JOB),
                passes("application.port.out.OutgoingAccountEvent"),
                passes("application.port.out.AccountClosure"),
                breaks(
                        "application.port.out.OutgoingPostingEvent",
                        "application.port.out.OutgoingPostingEvent.amount()" + NO_VERB,
                        "application.port.out.OutgoingPostingEvent.currency(String)" + NO_VERB,
                        "application.port.out.OutgoingPostingEvent.postedAt()" + NO_VERB),
                breaks(
                        "application.port.out.OutgoingFundsEvent",
                        "application.port.out.OutgoingFundsEvent.owner()" + NO_VERB),
                passes("domain.AccountOutcome"),
                breaks("application.port.out.FundsStorePort", "application.port.out.FundsStorePort.owner()" + NO_VERB),
                passes("application.port.out.OutgoingMoneyEvent"),
                passes("application.port.out.AccountingClientPort"),
                breaks(
                        "application.port.out.AccountingHoldPort",
                        "application.port.out.AccountingHoldPort.holdFunds(String)" + NOT_AN_RPC_NAME,
                        "application.port.out.AccountingHoldPort.lockFunds(String)" + NOT_AN_RPC_NAME,
                        "application.port.out.AccountingHoldPort.freezeFunds(String)" + NOT_AN_RPC_NAME),
                breaks(
                        "application.port.out.AccountingStorePort",
                        "application.port.out.AccountingStorePort" + NOT_A_PORT_NAME,
                        "application.port.out.AccountingStorePort.releaseReservation(String)" + NO_VERB),
                passes("application.port.out.AccountingRejectedException"),
                breaks(
                        "application.port.out.AccountingException",
                        "application.port.out.AccountingException" + NOT_AN_EXCEPTION_NAME),
                breaks(
                        "application.port.out.AccountingClosedException",
                        "application.port.out.AccountingClosedException" + NOT_AN_EXCEPTION_NAME),
                breaks("domain.AccountingFailedException", "domain.AccountingFailedException" + NOT_AN_EXCEPTION_NAME),
                passes("domain.FlaggedAccountDecision"),
                breaks("domain.FlaggedDecision", "domain.FlaggedDecision" + NO_TERM),
                passes("domain.AccountMovement"),
                breaks(
                        "domain.AccountAlteration",
                        "domain.AccountAlteration.reason()" + NO_VERB,
                        "domain.AccountAlteration.holder(int)" + NO_VERB),
                breaks("domain.AccountOrigin", "domain.AccountOrigin.owner()" + NO_VERB),
                breaks("application.service.AccountNotice", "application.service.AccountNotice.owner()" + NO_VERB),
                passes("application.port.out.OutgoingStatementEvent"),
                passes("application.port.in.PostAccountFeedUseCase"),
                passes("adapter.in.rest.BufferedAccountFeed"));
    }

    private static Arguments passes(String fixture) {
        return arguments(fixture, List.of());
    }

    private static Arguments breaks(String fixture, String... violations) {
        return arguments(fixture, List.of(violations));
    }

    private static Arguments breaksAsAPortName(String port) {
        String fixture = "application.port.out." + port;
        return breaks(fixture, fixture + NOT_A_PORT_NAME);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("fixtures")
    void judgesEachFixture(String fixture, List<String> violations) {
        String name = BASE_PACKAGE + "." + fixture;
        JavaClasses judged = FIXTURES.that(DescribedPredicate.describe(
                name,
                (JavaClass candidate) ->
                        candidate.getName().equals(name) || candidate.getName().startsWith(name + "$")));
        assertThat(judged).isNotEmpty();
        ArchRule rule = NamingRules.namesFollowTheDomain(BASE_PACKAGE, VOCABULARY);

        assertThat(rule.evaluate(judged).getFailureReport().getDetails())
                .containsExactlyInAnyOrderElementsOf(violations);
    }
}
