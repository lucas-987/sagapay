package dev.treyer.sagapay.ledger.application.port.out;

import dev.treyer.sagapay.ledger.domain.Account;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AccountStorePort {

    /** The account a transfer is about to move money of: held until the transaction ends, so that
     * other transfers on it wait. */
    Optional<Account> findForTransfer(UUID id);

    Optional<Account> find(UUID id);

    /** One read; an unknown id gives no entry. */
    List<Account> list(Collection<UUID> ids);

    Optional<Account> lookupByHandle(String handle);

    /** The sum of every account's balance, whatever its currency: the ledger holds one today. */
    BigDecimal computeTotalBalance();

    /** @return false when the balance is insufficient, and nothing is debited. */
    boolean tryPostDebit(UUID id, BigDecimal amount);

    void postCredit(UUID id, BigDecimal amount);

    /** Only {@code RegisterAccountUseCase} registers accounts, for the local seed. */
    Account register(Account account);
}
