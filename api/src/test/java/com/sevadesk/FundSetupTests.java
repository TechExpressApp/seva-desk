package com.sevadesk;

import com.sevadesk.donors.FundRepository;
import com.sevadesk.platform.TenantContext;
import com.sevadesk.platform.TenantRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/** ISKCON Somerset has the funds its website uses, so "New donation" in the admin always has funds to choose from. */
class FundSetupTests extends PostgresTestBase {

    @Autowired TenantRepository tenants;
    @Autowired FundRepository funds;

    @Test
    void somersetHasTheFundsItsWebsiteUses() {
        var names = new AtomicReference<List<String>>();
        TenantContext.runAs(tenants.findBySlugAndActiveTrue("iskconsomerset").orElseThrow().toRef(),
                () -> names.set(funds.findAll().stream().filter(f -> f.isActive()).map(f -> f.getName()).toList()));
        assertThat(names.get()).contains("General", "Sunday Feast", "Temple Construction", "Temple Maintenance", "Nitya Sevak", "Gita Jayanti")
                .doesNotContain("New Temple");
    }
}
