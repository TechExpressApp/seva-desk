package com.sevadesk.finance;

import com.sevadesk.contacts.ContactMatcher;
import com.sevadesk.contacts.Csv;
import com.sevadesk.platform.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Bulk entry of expenses from a CSV file (made from the downloadable template), e.g. a bank statement's payments or
 * expenses kept in a spreadsheet before SevaDesk. Every expense is linked to the contact responsible for it, the
 * person who paid, found the same way as for donations (existing contact by email, phone or name, else a new one),
 * so it shows on the contact and on "Expenses by person". A row that matches an expense recorded before this import (same day, person, amount and
 * purpose) is skipped, so a file uploaded twice is not counted twice; identical rows within one file are separate
 * payments. A preview runs the whole import and rolls it back, so its numbers are exactly what "Import" does.
 */
@Service
class ExpenseImport {

    private static final Logger log = LoggerFactory.getLogger(ExpenseImport.class);
    static final int MAX_ROWS = 5000;
    static final int MAX_ERRORS_SHOWN = 200;
    static final BigDecimal MAX_AMOUNT = new BigDecimal("10000000");

    /** The template's columns, in order. The first four are required, and each row needs the person who paid. */
    enum Column {
        DATE("Date"), AMOUNT("Amount"), PURPOSE("Purpose"), CATEGORY("Category"), FIRST_NAME("Paid by first name"),
        LAST_NAME("Paid by last name"), EMAIL("Paid by email"), PHONE("Paid by phone"), NOTES("Notes"),
        FULL_NAME(null);                                    // "Paid by" / "Responsible": one column with the whole name

        final String header;
        Column(String header) { this.header = header; }

        boolean required() { return ordinal() <= CATEGORY.ordinal(); }

        static Column byHeader(String h) {
            String key = normalize(h);
            for (Column c : values()) if (c.header != null && normalize(c.header).equals(key)) return c;
            return switch (key) {                      // common names from other spreadsheets and bank exports
                case "expensedate", "dateofexpense", "paidon", "paymentdate", "spenton", "datepaid" -> DATE;
                case "expenseamount", "total", "amountusd", "amount($)", "amount$", "amountpaid" -> AMOUNT;
                case "type", "expensetype", "expensepurpose", "for" -> PURPOSE;
                case "expensecategory", "categoryname", "head", "account", "class" -> CATEGORY;
                case "firstname", "first", "givenname", "responsiblefirstname", "spentbyfirstname" -> FIRST_NAME;
                case "lastname", "last", "surname", "familyname", "responsiblelastname", "spentbylastname" -> LAST_NAME;
                case "email", "emailaddress", "e-mail", "responsibleemail", "spentbyemail" -> EMAIL;
                case "phone", "mobile", "cell", "phonenumber", "responsiblephone", "spentbyphone" -> PHONE;
                case "note", "memo", "description", "details", "comments", "comment" -> NOTES;
                case "paidby", "responsible", "responsibleperson", "responsiblecontact", "spentby", "submittedby", "claimedby",
                     "name", "fullname" -> FULL_NAME;
                default -> null;
            };
        }

        static String normalize(String s) {
            return s == null ? "" : s.replace("*", "").replaceAll("[\\s_]+", "").toLowerCase(Locale.ROOT).strip();
        }
    }

    record RowProblem(int row, String message) {}

    /**
     * @param recorded   expenses that are (or, in a preview, would be) recorded
     * @param duplicates rows skipped because the same expense is already recorded
     */
    record Result(boolean saved, int rows, int recorded, BigDecimal total, int newContacts, int duplicates,
                  int skipped, List<RowProblem> problems, List<String> ignoredColumns) {}

    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final List<DateTimeFormatter> DATES = List.of(DateTimeFormatter.ISO_LOCAL_DATE,
            DateTimeFormatter.ofPattern("M/d/uuuu"), DateTimeFormatter.ofPattern("M-d-uuuu"),
            DateTimeFormatter.ofPattern("d MMM uuuu", Locale.ENGLISH), DateTimeFormatter.ofPattern("MMM d, uuuu", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("MMMM d, uuuu", Locale.ENGLISH));

    private final ExpenseService service;
    private final ExpenseRepository expenses;
    private final ContactMatcher matcher;

    ExpenseImport(ExpenseService service, ExpenseRepository expenses, ContactMatcher matcher) {
        this.service = service;
        this.expenses = expenses;
        this.matcher = matcher;
    }

    static String template() {
        StringBuilder s = new StringBuilder("\uFEFF");          // so Excel opens it as UTF-8
        List<String> headers = new ArrayList<>();
        for (Column c : Column.values()) {
            if (c.header != null) headers.add(c.required() ? c.header + " *" : c.header);
        }
        s.append(Csv.line(headers));
        return s.toString();
    }

    /** @param save false = preview only (everything is rolled back) */
    @Transactional
    Result run(byte[] file, boolean save) {
        List<List<String>> rows = Csv.parse(Csv.decode(file));
        if (rows.isEmpty()) throw new ImportProblem("The file is empty.");

        List<String> header = rows.getFirst();
        Map<Column, Integer> at = new LinkedHashMap<>();
        List<String> ignored = new ArrayList<>();
        for (int i = 0; i < header.size(); i++) {
            Column c = Column.byHeader(header.get(i));
            if (c == null) { if (!header.get(i).isBlank()) ignored.add(header.get(i).strip()); }
            else at.putIfAbsent(c, i);
        }
        List<String> missing = new ArrayList<>();
        for (Column c : Column.values()) if (c.required() && !at.containsKey(c)) missing.add(c.header);
        if (!missing.isEmpty()) {
            throw new ImportProblem("The first row must be the template's column names. Missing: "
                    + String.join(", ", missing) + ". Please start from the downloaded template.");
        }
        if (!at.containsKey(Column.FIRST_NAME) && !at.containsKey(Column.LAST_NAME) && !at.containsKey(Column.FULL_NAME)
                && !at.containsKey(Column.EMAIL) && !at.containsKey(Column.PHONE)) {
            throw new ImportProblem("Each expense must be linked to the person responsible for it. Add the \"Paid by first name\" column "
                    + "(and last name, email or phone). Please start from the downloaded template.");
        }
        int dataRows = rows.size() - 1;
        if (dataRows == 0) throw new ImportProblem("The file has the column names but no expenses below them.");
        if (dataRows > MAX_ROWS) throw new ImportProblem("Please import at most " + MAX_ROWS
                + " expenses at a time (this file has " + dataRows + "). Split it into smaller files.");

        Instant started = Instant.now();                         // expenses created from here on are this import's
        int recorded = 0, newContacts = 0, duplicates = 0;
        BigDecimal total = BigDecimal.ZERO;
        List<RowProblem> problems = new ArrayList<>();
        for (int r = 1; r < rows.size(); r++) {
            int rowNumber = r + 1;                                // as the spreadsheet numbers it
            if (rows.get(r).stream().allMatch(String::isBlank)) continue;   // an empty line at the end
            try {
                Parsed p = parse(rows.get(r), at);
                var match = matcher.findOrCreate(p.paidBy(), "expense import").orElseThrow();
                UUID contactId = match.contact().getId();
                if (expenses.alreadyRecorded(contactId, p.purpose(), p.amount(), p.date(), started)) {
                    duplicates++;
                    continue;
                }
                if (match.matchedBy() == ContactMatcher.MatchedBy.CREATED) newContacts++;
                service.record(new Expense(contactId, p.purpose(), p.category(), p.amount(), p.date(), p.notes()));
                recorded++;
                total = total.add(p.amount());
            } catch (ImportProblem e) {
                problems.add(new RowProblem(rowNumber, e.getMessage()));
            }
        }
        if (!save) TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
        else log.info("Imported expenses from CSV: {} recorded ({}), {} duplicates, {} skipped",
                recorded, total, duplicates, problems.size());
        return new Result(save, dataRows, recorded, total, newContacts, duplicates, problems.size(),
                problems.size() > MAX_ERRORS_SHOWN ? problems.subList(0, MAX_ERRORS_SHOWN) : problems, ignored);
    }

    // ---- one row ---------------------------------------------------------------------------------------------

    private record Parsed(LocalDate date, BigDecimal amount, ExpensePurpose purpose, ExpenseCategory category,
                          ContactMatcher.DonorDetails paidBy, String notes) {}

    private static Parsed parse(List<String> cells, Map<Column, Integer> at) {
        String dateText = text(cells, at, Column.DATE, 40);
        if (dateText == null) throw new ImportProblem("Date is missing.");
        String amountText = text(cells, at, Column.AMOUNT, 30);
        if (amountText == null) throw new ImportProblem("Amount is missing.");
        String purposeText = text(cells, at, Column.PURPOSE, 60);
        if (purposeText == null) throw new ImportProblem("Purpose is missing.");
        String categoryText = text(cells, at, Column.CATEGORY, 60);
        if (categoryText == null) throw new ImportProblem("Category is missing.");

        String email = text(cells, at, Column.EMAIL, 200);
        if (email != null) {
            if (!EMAIL.matcher(email).matches()) throw new ImportProblem("\"" + email + "\" is not a valid email address.");
            email = email.toLowerCase(Locale.ROOT);
        }
        String phone = text(cells, at, Column.PHONE, 30);
        if (phone != null && phone.replaceAll("[^0-9]", "").length() < 7) {
            throw new ImportProblem("\"" + phone + "\" doesn't look like a phone number.");
        }
        String first = text(cells, at, Column.FIRST_NAME, 100);
        String last = text(cells, at, Column.LAST_NAME, 100);
        if (first == null && last == null) {                      // a single "Paid by" / "Responsible" column
            var whole = ContactMatcher.DonorDetails.fromFullName(text(cells, at, Column.FULL_NAME, 200), email, phone);
            first = blankToNull(whole.firstName());
            last = blankToNull(whole.lastName());
        }
        var paidBy = new ContactMatcher.DonorDetails(first, last, email, phone);
        if (!paidBy.hasAny()) throw new ImportProblem("Who paid is missing. Fill in the responsible person's name, email or phone.");
        return new Parsed(date(dateText), amount(amountText), purpose(purposeText), category(categoryText), paidBy, text(cells, at, Column.NOTES, 500));
    }

    private static LocalDate date(String v) {
        for (DateTimeFormatter f : DATES) {
            try {
                LocalDate d = LocalDate.parse(v, f);
                if (d.isAfter(LocalDate.now(TenantContext.require().zone()))) {
                    throw new ImportProblem("Date \"" + v + "\" is in the future.");
                }
                if (d.getYear() < 2000) throw new ImportProblem("Date \"" + v + "\" is before the year 2000.");
                return d;
            } catch (DateTimeParseException ignored) {
                // try the next format
            }
        }
        throw new ImportProblem("Date \"" + v + "\" is not a date. Use YYYY-MM-DD (e.g. 2026-12-06) or MM/DD/YYYY.");
    }

    /** "$1,001.50", "1001.5", "-51" (a bank statement's debit) → the amount paid, at most two decimals. */
    private static BigDecimal amount(String v) {
        String cleaned = v.replaceAll("[\\s$,]", "");
        if (cleaned.startsWith("(") && cleaned.endsWith(")")) cleaned = cleaned.substring(1, cleaned.length() - 1);
        if (cleaned.startsWith("-")) cleaned = cleaned.substring(1);
        if (!cleaned.matches("\\d+(\\.\\d{1,2})?")) {
            throw new ImportProblem("Amount \"" + v + "\" is not a number (for example 51 or 1,001.50).");
        }
        BigDecimal a = new BigDecimal(cleaned).setScale(2);
        if (a.signum() <= 0) throw new ImportProblem("Amount must be more than 0.");
        if (a.compareTo(MAX_AMOUNT) > 0) throw new ImportProblem("Amount \"" + v + "\" is over 10,000,000. Please check it.");
        return a;
    }

    /** The purpose's name as SevaDesk shows it ("Building Maintenance"), ignoring case, spaces and punctuation. */
    static ExpensePurpose purpose(String v) {
        String k = key(v);
        for (ExpensePurpose p : ExpensePurpose.values()) {
            if (key(p.label()).equals(k) || key(p.name()).equals(k)) return p;
        }
        return switch (k) {
            case "maintenance", "repairs", "repair", "buildingrepairs", "utilities" -> ExpensePurpose.BUILDING_MAINTENANCE;
            case "deity", "deityseva", "worship", "puja", "pooja", "altar", "flowers" -> ExpensePurpose.DEITY_WORSHIP;
            case "groceries", "food", "kitchen", "prasadam" -> ExpensePurpose.GROCERY;
            case "book", "bookdistribution" -> ExpensePurpose.BOOKS;
            case "monk", "monks", "dakshina", "sannyasi" -> ExpensePurpose.MONK_DONATION;
            case "building", "newtemple", "templeconstruction" -> ExpensePurpose.CONSTRUCTION;
            case "misc", "miscellaneous", "general" -> ExpensePurpose.OTHER;
            default -> throw new ImportProblem("Purpose \"" + v + "\" is not one of: "
                    + Arrays.stream(ExpensePurpose.values()).map(ExpensePurpose::label).collect(Collectors.joining(", ")) + ".");
        };
    }

    /** The category's name as SevaDesk shows it ("Guest Expenses"), ignoring case, spaces and punctuation. */
    static ExpenseCategory category(String v) {
        String k = key(v);
        for (ExpenseCategory c : ExpenseCategory.values()) {
            if (key(c.label()).equals(k) || key(c.name()).equals(k)) return c;
        }
        return switch (k) {
            case "utility", "electricity", "electric", "gas", "water", "internet", "phone", "power" -> ExpenseCategory.UTILITIES;
            case "prasad", "prasadamkitchen", "kitchen", "food", "feast", "sundayfeast" -> ExpenseCategory.PRASADAM;
            case "festival", "event", "events", "utsav" -> ExpenseCategory.FESTIVALS;
            case "flower", "garland", "garlands" -> ExpenseCategory.FLOWERS;
            case "guest", "guests", "guestexpense", "guestexpences", "guestexpence", "hospitality" -> ExpenseCategory.GUEST_EXPENSES;
            case "construction", "newtemple", "building", "templebuilding" -> ExpenseCategory.TEMPLE_CONSTRUCTION;
            case "miscellaneous", "other", "others", "general" -> ExpenseCategory.MISC;
            case "maintenance", "repairs", "repair", "maintenancerepair", "maintenanceandrepairs", "repairsandmaintenance",
                 "repairsmaintenance" -> ExpenseCategory.MAINTENANCE_REPAIRS;
            case "donation", "charity", "dakshina", "gift", "gifts" -> ExpenseCategory.DONATIONS;
            case "lease", "rental", "rentals", "hallrent" -> ExpenseCategory.RENT;
            case "supply", "materials", "material", "stationery", "officesupplies", "cleaning", "cleaningsupplies" ->
                    ExpenseCategory.SUPPLIES;
            case "tax", "taxes", "fee", "fees", "taxesandfees", "taxfee", "bankfees", "bankcharges", "servicecharges",
                 "processingfees", "licence", "license", "permits" -> ExpenseCategory.TAXES_FEES;
            default -> throw new ImportProblem("Category \"" + v + "\" is not one of: "
                    + Arrays.stream(ExpenseCategory.values()).map(ExpenseCategory::label).collect(Collectors.joining(", ")) + ".");
        };
    }

    private static String key(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z]", "");
    }

    private static String text(List<String> cells, Map<Column, Integer> at, Column col, int max) {
        Integer i = at.get(col);
        if (i == null || i >= cells.size()) return null;
        String v = cells.get(i).strip().replaceAll("\\s+", " ");
        if (v.isEmpty()) return null;
        if (v.length() > max) {
            throw new ImportProblem((col.header == null ? "Paid by" : col.header) + " is longer than " + max + " characters.");
        }
        return v;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    /** A problem with the file or one row, explained for the person importing. */
    static class ImportProblem extends RuntimeException {
        ImportProblem(String message) { super(message); }
    }
}
