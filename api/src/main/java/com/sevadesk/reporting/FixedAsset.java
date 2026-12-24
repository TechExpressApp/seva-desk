package com.sevadesk.reporting;

import com.sevadesk.platform.TenantScopedEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.math.BigDecimal;

/** Something the temple owns, with its value, e.g. the temple building, deities or a van. Shown on the dashboard. */
@Entity
@Table(name = "fixed_asset")
public class FixedAsset extends TenantScopedEntity {

    private String name;
    private BigDecimal value;
    private String notes;

    protected FixedAsset() {}

    FixedAsset(String name, BigDecimal value, String notes) {
        update(name, value, notes);
    }

    void update(String name, BigDecimal value, String notes) {
        this.name = name.strip();
        this.value = value;
        this.notes = notes == null || notes.isBlank() ? null : notes.strip();
    }

    public String getName() { return name; }
    public BigDecimal getValue() { return value; }
    public String getNotes() { return notes; }
}
