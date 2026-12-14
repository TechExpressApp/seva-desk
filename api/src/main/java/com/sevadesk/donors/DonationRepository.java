package com.sevadesk.donors;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface DonationRepository extends JpaRepository<Donation, UUID> {
    Page<Donation> findAllByOrderByDonatedAtDesc(Pageable pageable);
    boolean existsByPaymentModeAndReference(Donation.PaymentMode mode, String reference);

    Page<Donation> findByContactIdOrderByDonatedAtDesc(UUID contactId, Pageable pageable);

    /**
     * A recorded (not voided) donation with these details in [from, to), created before {@code before}: spots a row
     * that was already imported, without counting donations recorded by the same import.
     */
    @org.springframework.data.jpa.repository.Query("""
        select count(d) > 0 from Donation d
        where d.status = com.sevadesk.donors.Donation.Status.RECORDED
          and ((:contactId is null and d.contactId is null) or d.contactId = :contactId)
          and d.fundId = :fundId and d.amount = :amount and d.paymentMode = :mode
          and coalesce(d.reference, '') = coalesce(cast(:reference as string), '')
          and d.donatedAt >= :from and d.donatedAt < :to and d.createdAt < :before
        """)
    boolean alreadyRecorded(@org.springframework.data.repository.query.Param("contactId") UUID contactId,
                            @org.springframework.data.repository.query.Param("fundId") UUID fundId,
                            @org.springframework.data.repository.query.Param("amount") java.math.BigDecimal amount,
                            @org.springframework.data.repository.query.Param("mode") Donation.PaymentMode mode,
                            @org.springframework.data.repository.query.Param("reference") String reference,
                            @org.springframework.data.repository.query.Param("from") java.time.Instant from,
                            @org.springframework.data.repository.query.Param("to") java.time.Instant to,
                            @org.springframework.data.repository.query.Param("before") java.time.Instant before);

    /** A person's giving history across their contact records, newest first. */
    java.util.List<Donation> findByContactIdInOrderByDonatedAtDesc(java.util.Collection<UUID> contactIds);
}
