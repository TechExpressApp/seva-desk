package com.sevadesk.donors;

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
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Bulk entry of donations from a CSV file (made from the downloadable template), e.g. a week of cash and check gifts
 * or gifts kept in a spreadsheet before SevaDesk. Each row becomes a donation with its own receipt number, linked to
 * the donor the same way as "New donation" (existing contact by email, phone or name, else a new one; no donor
 * details = anonymous). A row that matches a donation recorded before this import is skipped, so a file uploaded
 * twice is not counted twice; identical rows within one file are separate gifts (e.g. two $11 cash gifts). A preview runs the whole import and rolls it back, so its numbers are exactly what "Import" does.
 */
@Service
class DonationImport {

    private static final Logger log = LoggerFactory.getLogger(DonationImport.class);
    static final int MAX_ROWS = 5000;
    static final int MAX_ERRORS_SHOWN = 200;
    static final BigDecimal MAX_AMOUNT = new BigDecimal("1000000");

    /** The template's columns, in order. The first four are required. */
    enum Column {
        DATE("Date"), AMOUNT("Amount"), FUND("Fund"), PAYMENT_MODE("Payment mode"), REFERENCE("Reference"),
        FIRST_NAME("Donor first name"), LAST_NAME("Donor last name"), EMAIL("Donor email"), PHONE("Donor phone"),
        NOTES("Notes");

        final String header;
        Column(String header) { this.header = header; }

        boolean required() { return ordinal() <= PAYMENT_MODE.ordinal(); }

        static Column byHeader(String h) {
            String key = normalize(h);
            for (Column c : values()) if (normalize(c.header).equals(key)) return c;
            return switch (key) {                      // common names from other spreadsheets
                case "donationdate", "dateofdonation", "giftdate", "datereceived", "received" -> DATE;
                case "donationamount", "giftamount", "total", "amountusd", "amount($)", "amount$" -> AMOUNT;
                case "fundname", "purpose", "category", "seva", "designation" -> FUND;
                case "mode", "method", "paymentmethod", "paidby", "paymenttype", "type" -> PAYMENT_MODE;
                case "ref", "referenceno", "referencenumber", "checknumber", "checkno", "chequeno", "chequenumber",
                     "transactionid", "transaction", "zelleid", "confirmation", "confirmationnumber" -> REFERENCE;
                case "firstname", "first", "givenname" -> FIRST_NAME;
                case "lastname", "last", "surname", "familyname" -> LAST_NAME;
                case "email", "emailaddress", "e-mail" -> EMAIL;
                case "phone", "mobile", "cell", "phonenumber", "whatsapp" -> PHONE;
                case "note", "occasion", "memo", "comments", "comment" -> NOTES;
                default -> null;
            };
        }

        private static String normalize(String s) {
            return s == null ? "" : s.replace("*", "").replaceAll("[\\s_]+", "").toLowerCase(Locale.ROOT).strip();
        }
    }

    record RowProblem(int row, String message) {}

    /**
     * @param recorded   donations that are (or, in a preview, would be) recorded
     * @param duplicates rows skipped because the same donation is already recorded
     * @param newFunds   fund names in the file that don't exist yet and are created
     */
    record Result(boolean saved, int rows, int recorded, BigDecimal total, int newContacts, List<String> newFunds,
                  int duplicates, int skipped, List<RowProblem> problems, List<String> ignoredColumns) {}

    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final List<DateTimeFormatter> DATES = List.of(DateTimeFormatter.ISO_LOCAL_DATE,
            DateTimeFormatter.ofPattern("M/d/uuuu"), DateTimeFormatter.ofPattern("M-d-uuuu"),
            DateTimeFormatter.ofPattern("d MMM uuuu", Locale.ENGLISH), DateTimeFormatter.ofPattern("MMM d, uuuu", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("MMMM d, uuuu", Locale.ENGLISH));

    private final DonationService service;
    private final DonationRepository donations;
    private final FundRepository funds;
    private final ContactMatcher matcher;

    DonationImport(DonationService service, DonationRepository donations, FundRepository funds, ContactMatcher matcher) {
        this.service = service;
        this.donations = donations;
        this.funds = funds;
        this.matcher = matcher;
    }

    static String template() {
        StringBuilder s = new StringBuilder("﻿");          // so Excel opens it as UTF-8
        List<String> headers = new ArrayList<>();
        for (Column c : Column.values()) headers.add(c.required() ? c.header + " *" : c.header);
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
        int dataRows = rows.size() - 1;
        if (dataRows == 0) throw new ImportProblem("The file has the column names but no donations below them.");
        if (dataRows > MAX_ROWS) throw new ImportProblem("Please import at most " + MAX_ROWS
                + " donations at a time (this file has " + dataRows + "). Split it into smaller files.");

        var zone = TenantContext.require().zone();
        Instant started = Instant.now();                         // donations created from here on are this import's
        java.util.Set<String> onlineRefs = new java.util.HashSet<>();
        Map<String, Fund> fundsByName = new HashMap<>();
        for (Fund f : funds.findAll()) fundsByName.put(key(f.getName()), f);
        List<String> newFunds = new ArrayList<>();

        int recorded = 0, newContacts = 0, duplicates = 0;
        BigDecimal total = BigDecimal.ZERO;
        List<RowProblem> problems = new ArrayList<>();
        for (int r = 1; r < rows.size(); r++) {
            int rowNumber = r + 1;                                // as the spreadsheet numbers it
            try {
                Parsed p = parse(rows.get(r), at);

                Fund fund = fundsByName.get(key(p.fund()));
                if (fund == null) {                               // a fund the temple hasn't used yet
                    fund = funds.saveAndFlush(new Fund(p.fund(), true));
                    fundsByName.put(key(p.fund()), fund);
                    newFunds.add(p.fund());
                }

                var match = matcher.findOrCreate(new ContactMatcher.DonorDetails(p.firstName(), p.lastName(),
                        p.email(), p.phone()), "donation import");
                UUID contactId = match.map(m -> m.contact().getId()).orElse(null);

                Instant from = p.date().atStartOfDay(zone).toInstant();
                Instant to = p.date().plusDays(1).atStartOfDay(zone).toInstant();
                // An online payment reference is unique (one Stripe payment = one gift), even within the file.
                boolean onlineSeen = p.mode() == Donation.PaymentMode.ONLINE && p.reference() != null
                        && (!onlineRefs.add(p.reference())
                            || donations.existsByPaymentModeAndReference(Donation.PaymentMode.ONLINE, p.reference()));
                if (onlineSeen || donations.alreadyRecorded(contactId, fund.getId(), p.amount(), p.mode(), p.reference(),
                        from, to, started)) {
                    duplicates++;
                    continue;
                }
                if (match.isPresent() && match.get().matchedBy() == ContactMatcher.MatchedBy.CREATED) newContacts++;

                // noon on the day, so the date is the same in every time zone report
                Instant when = p.date().atTime(LocalTime.NOON).atZone(zone).toInstant();
                service.record(new DonationService.NewDonation(contactId, fund.getId(), p.amount(), p.mode(),
                        p.reference(), when, p.notes()), false);
                recorded++;
                total = total.add(p.amount());
            } catch (ImportProblem e) {
                problems.add(new RowProblem(rowNumber, e.getMessage()));
            }
        }
        if (!save) TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
        else log.info("Imported donations from CSV: {} recorded ({}), {} duplicates, {} skipped, new funds {}",
                recorded, total, duplicates, problems.size(), newFunds);
        return new Result(save, dataRows, recorded, total, newContacts, newFunds, duplicates, problems.size(),
                problems.size() > MAX_ERRORS_SHOWN ? problems.subList(0, MAX_ERRORS_SHOWN) : problems, ignored);
    }

    // ---- one row ---------------------------------------------------------------------------------------------

    private record Parsed(LocalDate date, BigDecimal amount, String fund, Donation.PaymentMode mode, String reference,
                          String firstName, String lastName, String email, String phone, String notes) {}

    private static Parsed parse(List<String> cells, Map<Column, Integer> at) {
        String dateText = text(cells, at, Column.DATE, 40);
        if (dateText == null) throw new ImportProblem("Date is missing.");
        String amountText = text(cells, at, Column.AMOUNT, 30);
        if (amountText == null) throw new ImportProblem("Amount is missing.");
        String fund = text(cells, at, Column.FUND, 100);
        if (fund == null) throw new ImportProblem("Fund is missing.");
        String modeText = text(cells, at, Column.PAYMENT_MODE, 40);
        if (modeText == null) throw new ImportProblem("Payment mode is missing.");

        String email = text(cells, at, Column.EMAIL, 200);
        if (email != null) {
            if (!EMAIL.matcher(email).matches()) throw new ImportProblem("\"" + email + "\" is not a valid email address.");
            email = email.toLowerCase(Locale.ROOT);
        }
        String phone = text(cells, at, Column.PHONE, 30);
        if (phone != null && phone.replaceAll("[^0-9]", "").length() < 7) {
            throw new ImportProblem("\"" + phone + "\" doesn't look like a phone number.");
        }
        return new Parsed(date(dateText), amount(amountText), fund, mode(modeText), text(cells, at, Column.REFERENCE, 100),
                text(cells, at, Column.FIRST_NAME, 100), text(cells, at, Column.LAST_NAME, 100), email, phone,
                text(cells, at, Column.NOTES, 500));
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

    /** "$1,001.50", "1001.5", "51" → the amount; must be more than 0 with at most two decimals. */
    private static BigDecimal amount(String v) {
        String cleaned = v.replaceAll("[\\s$,]", "");
        if (!cleaned.matches("\\d+(\\.\\d{1,2})?")) {
            throw new ImportProblem("Amount \"" + v + "\" is not a number (for example 51 or 1,001.50).");
        }
        BigDecimal a = new BigDecimal(cleaned).setScale(2);
        if (a.signum() <= 0) throw new ImportProblem("Amount must be more than 0.");
        if (a.compareTo(MAX_AMOUNT) > 0) throw new ImportProblem("Amount \"" + v + "\" is over 1,000,000. Please check it.");
        return a;
    }

    private static Donation.PaymentMode mode(String v) {
        String k = v.toLowerCase(Locale.ROOT).replaceAll("[^a-z]", "");
        return switch (k) {
            case "cash" -> Donation.PaymentMode.CASH;
            case "check", "cheque", "chq", "chk" -> Donation.PaymentMode.CHEQUE;
            case "zelle" -> Donation.PaymentMode.ZELLE;
            case "card", "creditcard", "debitcard", "credit", "debit", "visa", "mastercard", "amex" -> Donation.PaymentMode.CARD;
            case "banktransfer", "transfer", "bank", "ach", "wire", "directdeposit", "neft", "imps", "rtgs" ->
                    Donation.PaymentMode.BANK_TRANSFER;
            case "online", "stripe", "paypal", "website", "web" -> Donation.PaymentMode.ONLINE;
            case "inkind", "kind", "goods", "items" -> Donation.PaymentMode.IN_KIND;
            case "upi", "gpay", "phonepe", "paytm" -> Donation.PaymentMode.UPI;
            default -> throw new ImportProblem("Payment mode \"" + v + "\" is not one of: Cash, Check, Zelle, Card, "
                    + "Bank transfer, Online, In kind.");
        };
    }

    private static String text(List<String> cells, Map<Column, Integer> at, Column col, int max) {
        Integer i = at.get(col);
        if (i == null || i >= cells.size()) return null;
        String v = cells.get(i).strip().replaceAll("\\s+", " ");
        if (v.isEmpty()) return null;
        if (v.length() > max) throw new ImportProblem(col.header + " is longer than " + max + " characters.");
        return v;
    }

    private static String key(String fundName) {
        return fundName.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    /** A problem with the file or one row, explained for the person importing. */
    static class ImportProblem extends RuntimeException {
        ImportProblem(String message) { super(message); }
    }
}
