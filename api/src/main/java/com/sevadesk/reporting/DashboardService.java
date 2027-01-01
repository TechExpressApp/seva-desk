package com.sevadesk.reporting;

import com.sevadesk.finance.ExpenseCategory;
import com.sevadesk.platform.TenantContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * The dashboard's year at a glance: carry forward balance from the previous year (entered by an administrator),
 * this year's donations by fund and expenses by category, the remaining balance, fixed assets and liabilities.
 * "This year" is the temple's fiscal year (the same one receipt numbers use). Plain SQL; row-level security
 * scopes it to the current temple.
 */
@Service
public class DashboardService {

    public record Total(String name, BigDecimal amount) {}

    /** What the temple still owes on one loan or bill */
    public record Debt(UUID id, String name, BigDecimal amount, String notes) {}

    public record Asset(UUID id, String name, BigDecimal value, String notes) {}

    /**
     * @param carryForward     null until an administrator enters it for this year
     * @param remainingBalance carry forward (0 if not entered) + donations − expenses; fixed assets and liabilities are separate
     */
    public record Summary(String currency, String year, LocalDate yearStart, LocalDate yearEnd, BigDecimal carryForward,
                          BigDecimal donations, List<Total> donationsByFund, BigDecimal expenses,
                          List<Total> expensesByCategory, BigDecimal remainingBalance, BigDecimal fixedAssets,
                          List<Asset> assets, BigDecimal totalLiabilities, List<Debt> liabilities) {}

    private final JdbcTemplate jdbc;

    DashboardService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** REQUIRES_NEW so it can run from an after-commit listener with a fresh connection. */
    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public Summary summary() {
        var tenant = TenantContext.require();
        LocalDate start = yearStart(LocalDate.now(tenant.zone()), tenant.fiscalYearStart());
        LocalDate next = start.plusYears(1);
        String year = yearLabel(start, tenant.fiscalYearStart());
        var from = Timestamp.from(start.atStartOfDay(tenant.zone()).toInstant());
        var to = Timestamp.from(next.atStartOfDay(tenant.zone()).toInstant());

        BigDecimal carryForward = jdbc.query("select carry_forward from year_balance where fiscal_year = ?",
                rs -> rs.next() ? rs.getBigDecimal(1) : null, year);

        List<Total> byFund = jdbc.query("""
                select f.name, sum(d.amount) as total
                from donation d join fund f on f.id = d.fund_id
                where d.status = 'RECORDED' and d.donated_at >= ? and d.donated_at < ?
                group by f.name order by total desc, f.name
                """, (rs, i) -> new Total(rs.getString(1), rs.getBigDecimal(2)), from, to);

        List<Total> byCategory = jdbc.query("""
                select category, sum(amount) as total from expense
                where spent_on >= ? and spent_on < ?
                group by category order by total desc
                """, (rs, i) -> new Total(ExpenseCategory.valueOf(rs.getString(1)).label(), rs.getBigDecimal(2)),
                java.sql.Date.valueOf(start), java.sql.Date.valueOf(next));

        List<Asset> assets = jdbc.query("select id, name, value, notes from fixed_asset order by value desc, name",
                (rs, i) -> new Asset(rs.getObject(1, UUID.class), rs.getString(2), rs.getBigDecimal(3), rs.getString(4)));

        List<Debt> liabilities = jdbc.query("select id, name, amount, notes from liability order by amount desc, name",
                (rs, i) -> new Debt(rs.getObject(1, UUID.class), rs.getString(2), rs.getBigDecimal(3), rs.getString(4)));

        BigDecimal donations = sum(byFund);
        BigDecimal expenses = sum(byCategory);
        BigDecimal remaining = (carryForward == null ? BigDecimal.ZERO : carryForward).add(donations).subtract(expenses);
        BigDecimal fixedAssets = assets.stream().map(Asset::value).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal owed = liabilities.stream().map(Debt::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new Summary(tenant.currency(), year, start, next.minusDays(1), carryForward, donations, byFund,
                expenses, byCategory, remaining, fixedAssets, assets, owed, liabilities);
    }

    /** The current fiscal year's label, as receipt numbers use it ("2026", or "2026-27" for an April start). */
    public static String currentYear() {
        var tenant = TenantContext.require();
        return yearLabel(yearStart(LocalDate.now(tenant.zone()), tenant.fiscalYearStart()), tenant.fiscalYearStart());
    }

    static LocalDate yearStart(LocalDate today, int startMonth) {
        int y = today.getMonthValue() >= startMonth ? today.getYear() : today.getYear() - 1;
        return LocalDate.of(y, startMonth, 1);
    }

    static String yearLabel(LocalDate start, int startMonth) {
        return startMonth == 1 ? String.valueOf(start.getYear())
                : "%d-%02d".formatted(start.getYear(), (start.getYear() + 1) % 100);
    }

    private static BigDecimal sum(List<Total> totals) {
        return totals.stream().map(Total::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
