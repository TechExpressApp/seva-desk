package com.sevadesk.finance;

import com.sevadesk.platform.TenantScopedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/** Money the temple paid out: the contact responsible, when, how much and in which category. */
@Entity
@Table(name = "expense")
public class Expense extends TenantScopedEntity {

    @Column(name = "contact_id") private UUID contactId;
    @Enumerated(EnumType.STRING)
    private ExpenseCategory category;
    @Column(name = "fund_id") private UUID fundId;
    private BigDecimal amount;
    @Column(name = "spent_on") private LocalDate spentOn;
    private String notes;

    protected Expense() {}

    public Expense(UUID contactId, ExpenseCategory category, BigDecimal amount, LocalDate spentOn, String notes) {
        update(contactId, category, amount, spentOn, notes);
    }

    public void update(UUID contactId, ExpenseCategory category, BigDecimal amount, LocalDate spentOn, String notes) {
        this.contactId = contactId;
        this.category = category;
        this.amount = amount;
        this.spentOn = spentOn;
        this.notes = notes == null || notes.isBlank() ? null : notes.strip();
    }

    public UUID getContactId() { return contactId; }
    public ExpenseCategory getCategory() { return category; }
    public UUID getFundId() { return fundId; }
    public BigDecimal getAmount() { return amount; }
    public LocalDate getSpentOn() { return spentOn; }
    public String getNotes() { return notes; }
}
