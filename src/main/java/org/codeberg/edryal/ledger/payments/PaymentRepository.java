package org.codeberg.edryal.ledger.payments;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface PaymentRepository extends JpaRepository<Payment, UUID> {

    Optional<Payment> findByIdAndMerchantId(UUID id, UUID merchantId);

    /** The money currently held for open authorizations, per currency. */
    @Query("""
            SELECT new org.codeberg.edryal.ledger.payments.CurrencyTotal(p.currency, SUM(p.amount))
            FROM Payment p
            WHERE p.status = org.codeberg.edryal.ledger.payments.PaymentStatus.AUTHORIZED
            GROUP BY p.currency
            """)
    List<CurrencyTotal> sumAuthorizedByCurrency();

    /** Authorizations whose time is up, oldest first. Uses the partial index on {@code expires_at}. */
    @Query("""
            SELECT p.id
            FROM Payment p
            WHERE p.status = org.codeberg.edryal.ledger.payments.PaymentStatus.AUTHORIZED
              AND p.expiresAt <= :now
            ORDER BY p.expiresAt
            """)
    List<UUID> findIdsToExpire(Instant now, Limit limit);
}
