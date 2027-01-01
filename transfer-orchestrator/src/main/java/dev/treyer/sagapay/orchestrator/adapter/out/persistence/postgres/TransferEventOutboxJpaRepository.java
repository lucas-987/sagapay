package dev.treyer.sagapay.orchestrator.adapter.out.persistence.postgres;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

interface TransferEventOutboxJpaRepository extends JpaRepository<TransferEventOutboxRow, UUID> {

    // An array, so that the rows are picked once: a subquery joined to the delete may be run again
    // and pick more rows than the limit.
    @Transactional
    @Modifying
    @Query(value = """
                    delete from outbox
                    where id = any (array(
                        select id from outbox
                        where created_at < :storedBefore
                        order by created_at
                        limit :limit
                        for update skip locked))
                    """, nativeQuery = true)
    int deleteOldestStoredBefore(@Param("storedBefore") Instant storedBefore, @Param("limit") int limit);
}
