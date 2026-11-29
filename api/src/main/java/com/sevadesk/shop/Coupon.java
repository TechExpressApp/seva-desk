package com.sevadesk.shop;

import com.sevadesk.platform.TenantScopedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.LocalDate;

/** A percent-off code for the gift shop, e.g. GITA10 = 10% off the items (not shipping). */
@Entity
@Table(name = "shop_coupon")
public class Coupon extends TenantScopedEntity {

    private String code;
    @Column(name = "percent_off") private int percentOff;
    private boolean active = true;
    @Column(name = "expires_on") private LocalDate expiresOn;
    @Column(name = "max_uses") private Integer maxUses;
    @Column(name = "times_used") private int timesUsed;

    protected Coupon() {}

    Coupon(String code) {
        this.code = code;
    }

    public String getCode() { return code; }
    void setCode(String v) { code = v; }
    public int getPercentOff() { return percentOff; }
    void setPercentOff(int v) { percentOff = v; }
    public boolean isActive() { return active; }
    void setActive(boolean v) { active = v; }
    public LocalDate getExpiresOn() { return expiresOn; }
    void setExpiresOn(LocalDate v) { expiresOn = v; }
    public Integer getMaxUses() { return maxUses; }
    void setMaxUses(Integer v) { maxUses = v; }
    public int getTimesUsed() { return timesUsed; }

    void used() { timesUsed++; }

    /** @return why the code can't be used today, or null if it can */
    String problemOn(LocalDate today) {
        if (!active) return "That coupon code is no longer active.";
        if (expiresOn != null && today.isAfter(expiresOn)) return "That coupon code has expired.";
        if (maxUses != null && timesUsed >= maxUses) return "That coupon code has been fully used.";
        return null;
    }
}
