package com.sevadesk.mailings;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

interface MailingRepository extends JpaRepository<Mailing, UUID> {

    List<Mailing> findByEventIdOrderByCreatedAtDesc(UUID eventId);

    List<Mailing> findTop30ByEventIdIsNullOrderByCreatedAtDesc();

    List<Mailing> findByStatus(Mailing.Status status);
}

interface MailingRecipientRepository extends JpaRepository<MailingRecipient, UUID> {

    /** The next people to email, oldest mailing first. */
    @Query("""
            select r from MailingRecipient r, Mailing m
             where m.id = r.mailingId and m.status = com.sevadesk.mailings.Mailing.Status.SENDING
               and r.status = com.sevadesk.mailings.MailingRecipient.Status.PENDING
             order by m.createdAt, r.createdAt""")
    List<MailingRecipient> nextToSend(Pageable page);

    long countByStatusAndSentAtAfter(MailingRecipient.Status status, Instant since);

    long countByMailingIdAndStatus(UUID mailingId, MailingRecipient.Status status);

    long countByMailingId(UUID mailingId);

    List<MailingRecipient> findTop20ByMailingIdAndStatusOrderByEmail(UUID mailingId, MailingRecipient.Status status);

    @Modifying
    @Query("""
            update MailingRecipient r set r.status = com.sevadesk.mailings.MailingRecipient.Status.SKIPPED,
                   r.error = 'Sending was stopped'
             where r.mailingId = :mailingId and r.status = com.sevadesk.mailings.MailingRecipient.Status.PENDING""")
    int skipWaiting(@Param("mailingId") UUID mailingId);
}
