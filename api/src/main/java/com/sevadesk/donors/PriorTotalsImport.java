package com.sevadesk.donors;

import com.sevadesk.contacts.ContactMatcher;
import com.sevadesk.contacts.Csv;
import com.sevadesk.platform.TenantContext;
import jakarta.persistence.EntityManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Donors' totals from years before SevaDesk, from a CSV file (one row = one donor's total for one year). Each row is
 * matched to a contact like "New donation" does (email, then phone, then name); donors not found become new
 * contacts. The totals count in the Donors page's "Total given". Uploading the same year for a donor again replaces
 * its imported total (several rows for one donor and year in the same file are added up), so a corrected file can
 * simply be uploaded again. A preview runs everything and rolls it back.
 */
@Service
class PriorTotalsImport {

    private static final Logger log = LoggerFactory.getLogger(PriorTotalsImport.class);
    static final int MAX_ROWS = 10000;
    static final int MAX_ERRORS_SHOWN = 200;
    static final BigDecimal MAX_AMOUNT = new BigDecimal("100000000");

    enum Column {
        YEAR("Year"), AMOUNT("Amount"), FIRST_NAME("First name"), LAST_NAME("Last name"), NAME("Name"),
        EMAIL("Email"), PHONE("Phone"), GIFTS("Number of gifts");

        final String header;
        Column(String header) { this.header = header; }

        boolean required() { return this == YEAR || this == AMOUNT; }

        static Column byHeader(String h) {
            String key = normalize(h);
            for (Column c : values()) if (normalize(c.header).equals(key)) return c;
            return switch (key) {
                case "fiscalyear", "taxyear", "yr" -> YEAR;
                case "total", "totalamount", "totalgiven", "amountgiven", "donations", "donationtotal", "giving" -> AMOUNT;
                case "firstname", "first", "givenname", "donorfirstname" -> FIRST_NAME;
                case "lastname", "last", "surname", "familyname", "donorlastname" -> LAST_NAME;
                case "donor", "donorname", "fullname", "contact", "contactname" -> NAME;
                case "emailaddress", "e-mail", "donoremail" -> EMAIL;
                case "mobile", "cell", "phonenumber", "donorphone", "whatsapp" -> PHONE;
                case "gifts", "count", "numberofdonations", "donationcount", "giftcount" -> GIFTS;
                default -> null;
            };
        }

        private static String normalize(String s) {
            return s == null ? "" : s.replace("*", "").replaceAll("[\\s_]+", "").toLowerCase(Locale.ROOT).strip();
        }
    }

    record RowProblem(int row, String message) {}

    /**
     * @param totals      donor-years saved (or, in a preview, that would be)
     * @param replaced    of those, donor-years that already had an imported total (it is replaced)
     * @param byYear      year → amount in this file
     * @param overlapping years in the file that also have donations recorded in SevaDesk (the totals are added on top)
     */
    record Result(boolean saved, int rows, int totals, BigDecimal amount, int newContacts, int replaced,
                  Map<Integer, BigDecimal> byYear, List<Integer> overlapping, int skipped, List<RowProblem> problems,
                  List<String> ignoredColumns) {}

    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    private final ContactMatcher matcher;
    private final JdbcTemplate jdbc;
    private final EntityManager entityManager;

    PriorTotalsImport(ContactMatcher matcher, JdbcTemplate jdbc, EntityManager entityManager) {
        this.matcher = matcher;
        this.jdbc = jdbc;
        this.entityManager = entityManager;
    }

    static String template() {
        List<String> headers = new ArrayList<>();
        for (Column c : Column.values()) headers.add(c.required() ? c.header + " *" : c.header);
        return "\uFEFF" + Csv.line(headers);
    }

    /** @param save false = preview only (everything is rolled back) */
    @Transactional
    Result run(byte[] file, boolean save, String by) {
        List<List<String>> rows = Csv.parse(Csv.decode(file));
        if (rows.isEmpty()) throw new DonationImport.ImportProblem("The file is empty.");
        List<String> header = rows.getFirst();
        Map<Column, Integer> at = new LinkedHashMap<>();
        List<String> ignored = new ArrayList<>();
        for (int i = 0; i < header.size(); i++) {
            Column c = Column.byHeader(header.get(i));
            if (c == null) { if (!header.get(i).isBlank()) ignored.add(header.get(i).strip()); }
            else at.putIfAbsent(c, i);
        }
        if (!at.containsKey(Column.YEAR) || !at.containsKey(Column.AMOUNT)) {
            throw new DonationImport.ImportProblem("The first row must be the template's column names, with at least "
                    + "Year and Amount. Please start from the downloaded template.");
        }
        if (!at.containsKey(Column.NAME) && !at.containsKey(Column.FIRST_NAME) && !at.containsKey(Column.EMAIL)
                && !at.containsKey(Column.PHONE)) {
            throw new DonationImport.ImportProblem("The file needs the donor: a Name (or First name and Last name), "
                    + "Email or Phone column.");
        }
        int dataRows = rows.size() - 1;
        if (dataRows == 0) throw new DonationImport.ImportProblem("The file has the column names but no totals below them.");
        if (dataRows > MAX_ROWS) throw new DonationImport.ImportProblem("Please import at most " + MAX_ROWS + " rows at a time.");

        ZoneId zone = TenantContext.require().zone();
        int thisYear = LocalDate.now(zone).getYear();
        // contact → year → [amount, gifts (null = unknown)]
        Map<UUID, Map<Integer, Object[]>> sums = new LinkedHashMap<>();
        Map<Integer, BigDecimal> byYear = new TreeMap<>();
        List<RowProblem> problems = new ArrayList<>();
        int newContacts = 0;
        for (int r = 1; r < rows.size(); r++) {
            List<String> cells = rows.get(r);
            if (cells.stream().allMatch(String::isBlank)) continue;
            try {
                int year = year(text(cells, at, Column.YEAR, 10), thisYear);
                BigDecimal amount = amount(text(cells, at, Column.AMOUNT, 30));
                Integer gifts = gifts(text(cells, at, Column.GIFTS, 10));
                String email = text(cells, at, Column.EMAIL, 200);
                if (email != null) {
                    if (!EMAIL.matcher(email).matches()) throw new DonationImport.ImportProblem("\"" + email + "\" is not a valid email address.");
                    email = email.toLowerCase(Locale.ROOT);
                }
                String phone = text(cells, at, Column.PHONE, 30);
                if (phone != null && phone.replaceAll("[^0-9]", "").length() < 7) {
                    throw new DonationImport.ImportProblem("\"" + phone + "\" doesn't look like a phone number.");
                }
                String first = text(cells, at, Column.FIRST_NAME, 100), last = text(cells, at, Column.LAST_NAME, 100);
                String full = text(cells, at, Column.NAME, 200);
                var details = first != null || last != null
                        ? new ContactMatcher.DonorDetails(first, last, email, phone)
                        : ContactMatcher.DonorDetails.fromFullName(full, email, phone);
                if (!details.hasAny()) throw new DonationImport.ImportProblem("The donor is missing: give a name, email or phone.");
                var match = matcher.findOrCreate(details, "previous years import").orElseThrow();
                if (match.matchedBy() == ContactMatcher.MatchedBy.CREATED) newContacts++;

                Object[] s = sums.computeIfAbsent(match.contact().getId(), k -> new TreeMap<>())
                        .computeIfAbsent(year, k -> new Object[]{BigDecimal.ZERO, 0});
                s[0] = ((BigDecimal) s[0]).add(amount);
                s[1] = s[1] == null || gifts == null ? null : (Integer) s[1] + gifts;
                byYear.merge(year, amount, BigDecimal::add);
            } catch (DonationImport.ImportProblem e) {
                problems.add(new RowProblem(r + 1, e.getMessage()));
            }
        }
        entityManager.flush();                                   // new contacts, before the totals point at them

        int totals = 0, replaced = 0;
        BigDecimal amount = BigDecimal.ZERO;
        UUID tenant = TenantContext.require().id();
        for (var contact : sums.entrySet()) {
            for (var y : contact.getValue().entrySet()) {
                Object[] s = y.getValue();
                Boolean existed = jdbc.queryForObject("""
                        insert into donor_year_total (tenant_id, contact_id, year, amount, gifts, source, created_by)
                        values (?, ?, ?, ?, ?, 'IMPORT', ?)
                        on conflict (tenant_id, contact_id, year, source)
                        do update set amount = excluded.amount, gifts = excluded.gifts, created_by = excluded.created_by,
                                      created_at = now()
                        returning (xmax <> 0)""", Boolean.class,
                        tenant, contact.getKey(), y.getKey(), s[0], s[1], by);
                totals++;
                if (Boolean.TRUE.equals(existed)) replaced++;
                amount = amount.add((BigDecimal) s[0]);
            }
        }
        List<Integer> overlapping = new ArrayList<>();
        for (int year : byYear.keySet()) {
            Integer n = jdbc.queryForObject("select count(*) from donation where donated_at >= ? and donated_at < ?",
                    Integer.class, start(year, zone), start(year + 1, zone));
            if (n != null && n > 0) overlapping.add(year);
        }
        if (!save) TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
        else log.info("Imported previous-year totals: {} donor-years ({}), {} replaced, {} new contacts, {} skipped, by {}",
                totals, amount, replaced, newContacts, problems.size(), by);
        return new Result(save, dataRows, totals, amount, newContacts, replaced, byYear, overlapping, problems.size(),
                problems.size() > MAX_ERRORS_SHOWN ? problems.subList(0, MAX_ERRORS_SHOWN) : problems, ignored);
    }

    static Timestamp start(int year, ZoneId zone) {
        return Timestamp.from(LocalDate.of(year, 1, 1).atStartOfDay(zone).toInstant());
    }

    private static int year(String v, int thisYear) {
        if (v == null) throw new DonationImport.ImportProblem("Year is missing.");
        if (!v.matches("\\d{4}")) throw new DonationImport.ImportProblem("Year \"" + v + "\" is not a year (for example 2024).");
        int y = Integer.parseInt(v);
        if (y < 1950) throw new DonationImport.ImportProblem("Year " + y + " is before 1950.");
        if (y >= thisYear) {
            throw new DonationImport.ImportProblem("Year " + y + " isn't over yet; only earlier years can be loaded. "
                    + "Record this year's gifts as donations.");
        }
        return y;
    }

    private static BigDecimal amount(String v) {
        if (v == null) throw new DonationImport.ImportProblem("Amount is missing.");
        String cleaned = v.replaceAll("[\\s$,]", "");
        if (!cleaned.matches("\\d+(\\.\\d{1,2})?")) {
            throw new DonationImport.ImportProblem("Amount \"" + v + "\" is not a number (for example 501 or 1,001.50).");
        }
        BigDecimal a = new BigDecimal(cleaned).setScale(2);
        if (a.signum() <= 0) throw new DonationImport.ImportProblem("Amount must be more than 0.");
        if (a.compareTo(MAX_AMOUNT) > 0) throw new DonationImport.ImportProblem("Amount \"" + v + "\" is too large. Please check it.");
        return a;
    }

    private static Integer gifts(String v) {
        if (v == null) return null;
        if (!v.matches("\\d{1,6}")) throw new DonationImport.ImportProblem("Number of gifts \"" + v + "\" is not a whole number.");
        return Integer.parseInt(v);
    }

    private static String text(List<String> cells, Map<Column, Integer> at, Column col, int max) {
        Integer i = at.get(col);
        if (i == null || i >= cells.size()) return null;
        String v = cells.get(i).strip().replaceAll("\\s+", " ");
        if (v.isEmpty()) return null;
        if (v.length() > max) throw new DonationImport.ImportProblem(col.header + " is longer than " + max + " characters.");
        return v;
    }
}
