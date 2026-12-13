package dev.treyer.sagapay.ledger.adapter.out.persistence.postgres;

import dev.treyer.sagapay.ledger.application.port.out.AccountPort;
import dev.treyer.sagapay.ledger.domain.Account;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Component
class AccountPostgresAdapter implements AccountPort {

    private final AccountJpaRepository repository;

    AccountPostgresAdapter(AccountJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public Optional<Account> findByIdForUpdate(UUID id) {
        return repository.findByIdForUpdate(id);
    }

    @Override
    public Optional<Account> findById(UUID id) {
        return repository.findById(id);
    }

    @Override
    public List<Account> findAllById(Collection<UUID> ids) {
        return repository.findAllById(ids);
    }

    @Override
    public Optional<Account> findByHandle(String handle) {
        return repository.findByHandle(handle);
    }

    @Override
    public int debitIfSufficientFunds(UUID id, BigDecimal amount) {
        return repository.debitIfSufficientFunds(id, amount);
    }

    @Override
    public void credit(UUID id, BigDecimal amount) {
        repository.credit(id, amount);
    }

    @Override
    public Account create(Account account) {
        return repository.save(account);
    }
}
