package com.sevadesk.reporting;

import com.sevadesk.platform.TenantScopedEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.math.BigDecimal;

/** Something the temple owes, with the amount outstanding, e.g. a mortgage or a loan. Shown on the dashboard. */
@Entity
@Table(name = "liability")
public class Liability extends TenantScopedEntity {

    private String name;
    private BigDecimal amount;
    private String notes;

    protected Liability() {}

    Liability(String name, BigDecimal amount, String notes) {
        update(name, amount, notes);
    }

    void update(String name, BigDecimal amount, String notes) {
        this.name = name.strip();
        this.amount = amount;
        this.notes = notes == null || notes.isBlank() ? null : notes.strip();
    }

    public String getName() { return name; }
    public BigDecimal getAmount() { return amount; }
    public String getNotes() { return notes; }
}
