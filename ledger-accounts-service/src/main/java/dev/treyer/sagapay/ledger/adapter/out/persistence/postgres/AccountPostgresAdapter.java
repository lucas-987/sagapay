package dev.treyer.sagapay.ledger.adapter.out.persistence.postgres;

import dev.treyer.sagapay.ledger.application.port.out.AccountStorePort;
import dev.treyer.sagapay.ledger.domain.Account;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Component
class AccountPostgresAdapter implements AccountStorePort {

    private final AccountJpaRepository repository;

    AccountPostgresAdapter(AccountJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public Optional<Account> findForTransfer(UUID id) {
        return repository.findByIdForUpdate(id);
    }

    @Override
    public Optional<Account> find(UUID id) {
        return repository.findById(id);
    }

    @Override
    public List<Account> list(Collection<UUID> ids) {
        return repository.findAllById(ids);
    }

    @Override
    public Optional<Account> lookupByHandle(String handle) {
        return repository.findByHandle(handle);
    }

    @Override
    public BigDecimal computeTotalBalance() {
        return repository.sumBalances();
    }

    @Override
    public boolean tryPostDebit(UUID id, BigDecimal amount) {
        return repository.debitIfSufficientFunds(id, amount) > 0;
    }

    @Override
    public void postCredit(UUID id, BigDecimal amount) {
        repository.credit(id, amount);
    }

    @Override
    public Account register(Account account) {
        return repository.save(account);
    }
}
