package dev.treyer.sagapay.buildrules.fixtures.adapter.out.persistence.postgres;

import dev.treyer.sagapay.buildrules.fixtures.application.port.out.AccountStorePort;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.repository.Repository;

import java.util.List;

interface AccountJpaRepository extends JpaRepository<String, String> {

    List<String> findByOwnerOrderByIdAsc(String owner);

    boolean existsByOwner(String owner);
}

interface AccountRepository extends JpaRepository<String, String> {}

interface PostingPostgresRepository extends Repository<String, String> {}

interface PostingJdbcRepository extends Repository<String, String> {}

abstract class AccountSqlAdapter implements AccountStorePort {}
