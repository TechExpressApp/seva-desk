package com.sevadesk.donors;

import com.sevadesk.contacts.ContactRepository;
import com.sevadesk.platform.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Service
public class DonationService {

    private static final Logger log = LoggerFactory.getLogger(DonationService.class);

    public record NewDonation(UUID contactId, UUID fundId, BigDecimal amount, Donation.PaymentMode paymentMode,
                              String reference, Instant donatedAt, String notes) {}

    private final DonationRepository donations;
    private final FundRepository funds;
    private final ContactRepository contacts;
    private final ReceiptNumbers receiptNumbers;
    private final ApplicationEventPublisher events;
    private final DonationArchive archive;

    DonationService(DonationRepository donations, FundRepository funds, ContactRepository contacts,
                    ReceiptNumbers receiptNumbers, ApplicationEventPublisher events, DonationArchive archive) {
        this.archive = archive;
        this.donations = donations;
        this.funds = funds;
        this.contacts = contacts;
        this.receiptNumbers = receiptNumbers;
        this.events = events;
    }

    @Transactional
    public Donation record(NewDonation d) {
        return record(d, true);
    }

    /** @param announce false for bulk imports: skips the live dashboard refresh for every single donation */
    @Transactional
    Donation record(NewDonation d, boolean announce) {
        var tenant = TenantContext.require();
        Fund fund = funds.findById(d.fundId()).orElseThrow(() -> new IllegalArgumentException("Unknown fund"));
        String donorName = d.contactId() == null ? "Anonymous"
                : contacts.findById(d.contactId()).orElseThrow(() -> new IllegalArgumentException("Unknown contact")).getFullName();
        Instant when = d.donatedAt() == null ? Instant.now() : d.donatedAt();
        notArchived(when);

        var donation = donations.save(new Donation(d.contactId(), fund.getId(), d.amount(), tenant.currency(),
                d.paymentMode(), d.reference(), when, receiptNumbers.next(when), d.notes()));

        if (announce) {
            events.publishEvent(new DonationRecorded(tenant.id(), donation.getId(), donation.getReceiptNo(),
                    donation.getAmount(), fund.getName(), donorName, d.paymentMode().name(), false));
        }
        return donation;
    }

    /**
     * Corrects a recorded donation (an administrator's fix: wrong amount, fund, donor, date, ...). The receipt number
     * stays, so the date must stay in the same fiscal year; donatedAt null keeps the date as it was.
     */
    @Transactional
    public Donation update(UUID id, NewDonation d, String by) {
        var tenant = TenantContext.require();
        var donation = donations.findById(id).orElseThrow(() -> new IllegalArgumentException("Unknown donation"));
        Fund fund = funds.findById(d.fundId()).orElseThrow(() -> new IllegalArgumentException("Unknown fund"));
        String donorName = d.contactId() == null ? "Anonymous"
                : contacts.findById(d.contactId()).orElseThrow(() -> new IllegalArgumentException("Unknown contact")).getFullName();
        Instant when = d.donatedAt() == null ? donation.getDonatedAt() : d.donatedAt();
        notArchived(when);
        String was = ReceiptNumbers.fiscalYear(java.time.LocalDate.ofInstant(donation.getDonatedAt(), tenant.zone()), tenant.fiscalYearStart());
        String now = ReceiptNumbers.fiscalYear(java.time.LocalDate.ofInstant(when, tenant.zone()), tenant.fiscalYearStart());
        if (!was.equals(now)) {
            throw new IllegalArgumentException("Receipt " + donation.getReceiptNo() + " belongs to " + was
                    + ", so its date must stay in " + was + ". To move it to " + now + ", void it and record it again.");
        }
        log.info("Donation {} corrected by {}: amount {} -> {}, fund {} -> {}, contact {} -> {}, mode {} -> {}, date {} -> {}",
                donation.getReceiptNo(), by, donation.getAmount(), d.amount(), donation.getFundId(), fund.getId(),
                donation.getContactId(), d.contactId(), donation.getPaymentMode(), d.paymentMode(), donation.getDonatedAt(), when);
        donation.correct(d.contactId(), fund.getId(), d.amount(), d.paymentMode(), d.reference(), when, d.notes());
        events.publishEvent(new DonationRecorded(tenant.id(), donation.getId(), donation.getReceiptNo(),
                donation.getAmount(), fund.getName(), donorName, d.paymentMode().name(), false));
        return donation;
    }

    /** A donation can't go into a year that has been archived (its totals are already final). */
    private void notArchived(Instant when) {
        int year = java.time.LocalDate.ofInstant(when, TenantContext.require().zone()).getYear();
        if (archive.isArchived(year)) {
            throw new IllegalArgumentException("The " + year + " donations have been archived, so no donation can be "
                    + "recorded in " + year + ".");
        }
    }

    @Transactional
    public Donation voidDonation(UUID id, String reason) {
        var donation = donations.findById(id).orElseThrow(() -> new IllegalArgumentException("Unknown donation"));
        donation.voidWith(reason);
        events.publishEvent(new DonationRecorded(donation.getTenantId(), donation.getId(), donation.getReceiptNo(),
                donation.getAmount(), null, null, donation.getPaymentMode().name(), true));
        return donation;
    }
}
