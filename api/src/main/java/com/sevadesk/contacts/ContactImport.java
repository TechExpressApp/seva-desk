package com.sevadesk.contacts;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Bulk import of contacts from a CSV file (made from the downloadable template). Each row is matched to an existing
 * contact (email, then phone with the same first name, then full name) and only fills in what that contact is
 * missing; otherwise it becomes a new contact. A preview runs the whole import and then rolls it back, so the numbers
 * it shows are exactly what "Import" will do.
 */
@Service
class ContactImport {

    private static final Logger log = LoggerFactory.getLogger(ContactImport.class);
    static final int MAX_ROWS = 5000;
    static final int MAX_ERRORS_SHOWN = 200;

    /** The template's columns, in order. The first is required. */
    enum Column {
        FIRST_NAME("First name"), LAST_NAME("Last name"), EMAIL("Email"), PHONE("Phone"),
        ADDRESS1("Address line 1"), ADDRESS2("Address line 2"), CITY("City"), STATE("State"), ZIP("ZIP"), COUNTRY("Country"),
        BIRTH_DATE("Birth date"), GOTRA("Gotra"), NAKSHATRA("Nakshatra"),
        INITIATED_NAME("Initiated name"), SPIRITUAL_MASTER("Spiritual master"), DEVOTEE_STATUS("Devotee status"),
        SPOUSE_NAME("Spouse name"), SPOUSE_BIRTH_DATE("Spouse birth date"),
        CHILD1_NAME("Child 1 name"), CHILD1_BIRTH_DATE("Child 1 birth date"),
        CHILD2_NAME("Child 2 name"), CHILD2_BIRTH_DATE("Child 2 birth date"),
        CHILD3_NAME("Child 3 name"), CHILD3_BIRTH_DATE("Child 3 birth date"),
        OK_TO_EMAIL("OK to email"), OK_TO_WHATSAPP("OK to WhatsApp"), NOTES("Notes");

        final String header;
        Column(String header) { this.header = header; }

        static Column byHeader(String h) {
            String key = normalize(h);
            for (Column c : values()) if (normalize(c.header).equals(key)) return c;
            return switch (key) {                      // common names from other systems
                case "firstname", "first", "givenname" -> FIRST_NAME;
                case "lastname", "last", "surname", "familyname" -> LAST_NAME;
                case "emailaddress", "e-mail" -> EMAIL;
                case "mobile", "cell", "phonenumber", "whatsapp", "whatsappnumber" -> PHONE;
                case "address", "street", "streetaddress", "address1" -> ADDRESS1;
                case "address2" -> ADDRESS2;
                case "zipcode", "postalcode", "pincode", "postcode" -> ZIP;
                case "dateofbirth", "dob", "birthday" -> BIRTH_DATE;
                default -> null;
            };
        }

        private static String normalize(String s) {
            return s == null ? "" : s.replace("*", "").replaceAll("[\\s_]+", "").toLowerCase(Locale.ROOT).strip();
        }
    }

    record RowProblem(int row, String message) {}

    record Result(boolean saved, int rows, int created, int updated, int unchanged, int skipped,
                  List<RowProblem> problems, List<String> ignoredColumns) {}

    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final List<DateTimeFormatter> DATES = List.of(DateTimeFormatter.ISO_LOCAL_DATE,
            DateTimeFormatter.ofPattern("M/d/uuuu"), DateTimeFormatter.ofPattern("M-d-uuuu"),
            DateTimeFormatter.ofPattern("d MMM uuuu", Locale.ENGLISH), DateTimeFormatter.ofPattern("MMM d, uuuu", Locale.ENGLISH));

    private final ContactRepository contacts;
    private final ContactMatcher matcher;

    ContactImport(ContactRepository contacts, ContactMatcher matcher) {
        this.contacts = contacts;
        this.matcher = matcher;
    }

    static String template() {
        StringBuilder s = new StringBuilder("﻿");          // so Excel opens it as UTF-8
        List<String> headers = new ArrayList<>();
        for (Column c : Column.values()) headers.add(c == Column.FIRST_NAME ? c.header + " *" : c.header);
        s.append(Csv.line(headers));
        return s.toString();
    }

    /** @param save false = preview only (everything is rolled back) */
    @Transactional
    Result run(byte[] file, boolean save, String source) {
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
        if (!at.containsKey(Column.FIRST_NAME)) {
            throw new ImportProblem("The first row must be the template's column names, including \"First name\". "
                    + "Please start from the downloaded template.");
        }
        int dataRows = rows.size() - 1;
        if (dataRows == 0) throw new ImportProblem("The file has the column names but no contacts below them.");
        if (dataRows > MAX_ROWS) throw new ImportProblem("Please import at most " + MAX_ROWS
                + " contacts at a time (this file has " + dataRows + "). Split it into smaller files.");

        int created = 0, updated = 0, unchanged = 0;
        List<RowProblem> problems = new ArrayList<>();
        for (int r = 1; r < rows.size(); r++) {
            int rowNumber = r + 1;                                // as the spreadsheet numbers it
            List<String> cells = rows.get(r);
            try {
                Parsed p = parse(cells, at);
                switch (apply(p, source)) {
                    case CREATED -> created++;
                    case UPDATED -> updated++;
                    case UNCHANGED -> unchanged++;
                }
            } catch (ImportProblem e) {
                problems.add(new RowProblem(rowNumber, e.getMessage()));
            }
        }
        if (!save) TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
        else log.info("Imported contacts from CSV: {} new, {} updated, {} unchanged, {} skipped", created, updated,
                unchanged, problems.size());
        return new Result(save, dataRows, created, updated, unchanged, problems.size(),
                problems.size() > MAX_ERRORS_SHOWN ? problems.subList(0, MAX_ERRORS_SHOWN) : problems, ignored);
    }

    // ---- one row ---------------------------------------------------------------------------------------------

    private record Parsed(String firstName, String lastName, String email, String phone, String city,
                          String gotra, String nakshatra, LocalDate birthDate, String initiatedName,
                          String spiritualMaster, DevoteeStatus status, Family family, Boolean okEmail,
                          Boolean okWhatsapp, Map<String, String> extra) {}

    private enum Outcome { CREATED, UPDATED, UNCHANGED }

    private static Parsed parse(List<String> cells, Map<Column, Integer> at) {
        String first = text(cells, at, Column.FIRST_NAME, 100);
        if (first == null) throw new ImportProblem("First name is missing.");
        String email = text(cells, at, Column.EMAIL, 200);
        if (email != null) {
            if (!EMAIL.matcher(email).matches()) throw new ImportProblem("\"" + email + "\" is not a valid email address.");
            email = email.toLowerCase(Locale.ROOT);
        }
        String phone = text(cells, at, Column.PHONE, 30);
        if (phone != null && phone.replaceAll("[^0-9]", "").length() < 7) {
            throw new ImportProblem("\"" + phone + "\" doesn't look like a phone number.");
        }
        Map<String, String> extra = new LinkedHashMap<>();
        put(extra, "addressLine1", text(cells, at, Column.ADDRESS1, 200));
        put(extra, "addressLine2", text(cells, at, Column.ADDRESS2, 200));
        put(extra, "state", text(cells, at, Column.STATE, 100));
        put(extra, "zip", text(cells, at, Column.ZIP, 20));
        put(extra, "country", text(cells, at, Column.COUNTRY, 100));
        put(extra, "notes", text(cells, at, Column.NOTES, 2000));

        var spouse = member(cells, at, Column.SPOUSE_NAME, Column.SPOUSE_BIRTH_DATE);
        var kids = new ArrayList<Family.Member>();
        for (var pair : List.of(List.of(Column.CHILD1_NAME, Column.CHILD1_BIRTH_DATE),
                List.of(Column.CHILD2_NAME, Column.CHILD2_BIRTH_DATE), List.of(Column.CHILD3_NAME, Column.CHILD3_BIRTH_DATE))) {
            var m = member(cells, at, pair.get(0), pair.get(1));
            if (m != null) kids.add(m);
        }
        return new Parsed(first, text(cells, at, Column.LAST_NAME, 100), email, phone,
                text(cells, at, Column.CITY, 100), text(cells, at, Column.GOTRA, 60), text(cells, at, Column.NAKSHATRA, 60),
                date(cells, at, Column.BIRTH_DATE), text(cells, at, Column.INITIATED_NAME, 100),
                text(cells, at, Column.SPIRITUAL_MASTER, 100), status(text(cells, at, Column.DEVOTEE_STATUS, 40)),
                spouse == null && kids.isEmpty() ? null : new Family(spouse, kids),
                yesNo(cells, at, Column.OK_TO_EMAIL), yesNo(cells, at, Column.OK_TO_WHATSAPP), extra);
    }

    private Outcome apply(Parsed p, String source) {
        var match = matcher.find(new ContactMatcher.DonorDetails(p.firstName(), p.lastName(), p.email(), p.phone()), true);
        if (match.isEmpty()) {
            var c = new Contact(p.firstName(), p.lastName());
            c.setEmail(p.email());
            c.setPhone(p.phone());
            c.setCity(p.city());
            c.setGotra(p.gotra());
            c.setNakshatra(p.nakshatra());
            c.setBirthDate(p.birthDate());
            c.setInitiatedName(p.initiatedName());
            c.setSpiritualMaster(p.spiritualMaster());
            c.setDevoteeStatus(p.status());
            c.setConsentEmail(!Boolean.FALSE.equals(p.okEmail()));      // blank means Yes
            c.setConsentWhatsapp(!Boolean.FALSE.equals(p.okWhatsapp()));
            Map<String, Object> fields = new HashMap<>(p.extra());
            fields.put("source", source);
            c.setCustomFields(fields);
            if (p.family() != null) c.setFamily(p.family());
            contacts.saveAndFlush(c);                // later rows in the same file can match it
            return Outcome.CREATED;
        }

        // An existing contact: fill in only what is missing, never overwrite.
        Contact c = match.get().contact();
        boolean changed = false;
        if (blank(c.getLastName()) && p.lastName() != null) { c.setLastName(p.lastName()); changed = true; }
        if (blank(c.getEmail()) && p.email() != null) { c.setEmail(p.email()); changed = true; }
        if (blank(c.getPhone()) && p.phone() != null) { c.setPhone(p.phone()); changed = true; }
        if (blank(c.getCity()) && p.city() != null) { c.setCity(p.city()); changed = true; }
        if (blank(c.getGotra()) && p.gotra() != null) { c.setGotra(p.gotra()); changed = true; }
        if (blank(c.getNakshatra()) && p.nakshatra() != null) { c.setNakshatra(p.nakshatra()); changed = true; }
        if (c.getBirthDate() == null && p.birthDate() != null) { c.setBirthDate(p.birthDate()); changed = true; }
        if (blank(c.getInitiatedName()) && p.initiatedName() != null) { c.setInitiatedName(p.initiatedName()); changed = true; }
        if (blank(c.getSpiritualMaster()) && p.spiritualMaster() != null) { c.setSpiritualMaster(p.spiritualMaster()); changed = true; }
        if (c.getDevoteeStatus() == null && p.status() != null) { c.setDevoteeStatus(p.status()); changed = true; }
        if (!c.isConsentEmail() && Boolean.TRUE.equals(p.okEmail())) { c.setConsentEmail(true); changed = true; }
        if (!c.isConsentWhatsapp() && Boolean.TRUE.equals(p.okWhatsapp())) { c.setConsentWhatsapp(true); changed = true; }
        Map<String, Object> fields = new HashMap<>(c.getCustomFields() == null ? Map.of() : c.getCustomFields());
        for (var e : p.extra().entrySet()) {
            Object old = fields.get(e.getKey());
            if (old == null || old.toString().isBlank()) { fields.put(e.getKey(), e.getValue()); changed = true; }
        }
        if (!Objects.equals(fields, c.getCustomFields())) c.setCustomFields(fields);
        if (c.getFamily().isEmpty() && p.family() != null) { c.setFamily(p.family()); changed = true; }
        if (changed) contacts.saveAndFlush(c);
        return changed ? Outcome.UPDATED : Outcome.UNCHANGED;
    }

    // ---- cell helpers ----------------------------------------------------------------------------------------

    private static String text(List<String> cells, Map<Column, Integer> at, Column col, int max) {
        Integer i = at.get(col);
        if (i == null || i >= cells.size()) return null;
        // Notes may have several lines; everything else is one line with single spaces.
        String v = col == Column.NOTES ? cells.get(i).strip().replace("\r\n", "\n")
                : cells.get(i).strip().replaceAll("\\s+", " ");
        if (v.isEmpty()) return null;
        if (v.length() > max) throw new ImportProblem(col.header + " is longer than " + max + " characters.");
        return v;
    }

    private static LocalDate date(List<String> cells, Map<Column, Integer> at, Column col) {
        String v = text(cells, at, col, 40);
        if (v == null) return null;
        for (DateTimeFormatter f : DATES) {
            try {
                LocalDate d = LocalDate.parse(v, f);
                if (d.isAfter(LocalDate.now()) || d.getYear() < 1900) {
                    throw new ImportProblem(col.header + " \"" + v + "\" is not a real birth date.");
                }
                return d;
            } catch (DateTimeParseException ignored) {
                // try the next format
            }
        }
        throw new ImportProblem(col.header + " \"" + v + "\" is not a date. Use YYYY-MM-DD (e.g. 1985-04-23) or MM/DD/YYYY.");
    }

    private static Family.Member member(List<String> cells, Map<Column, Integer> at, Column name, Column birth) {
        String n = text(cells, at, name, 100);
        LocalDate d = date(cells, at, birth);
        return n == null && d == null ? null : new Family.Member(n, d);
    }

    private static Boolean yesNo(List<String> cells, Map<Column, Integer> at, Column col) {
        String v = text(cells, at, col, 10);
        if (v == null) return null;
        return switch (v.toLowerCase(Locale.ROOT)) {
            case "yes", "y", "true", "1", "x" -> true;
            case "no", "n", "false", "0" -> false;
            default -> throw new ImportProblem(col.header + " must be Yes or No (it is \"" + v + "\").");
        };
    }

    private static DevoteeStatus status(String v) {
        if (v == null) return null;
        String k = v.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        return switch (k) {
            case "visitor", "newcomer", "guest" -> DevoteeStatus.VISITOR;
            case "practicing", "practising", "practicingdevotee" -> DevoteeStatus.PRACTICING;
            case "shelter", "sheltered" -> DevoteeStatus.SHELTER;
            case "firstinitiated", "1stinitiated", "harinamainitiated", "harinama", "initiated" -> DevoteeStatus.FIRST_INITIATED;
            case "secondinitiated", "2ndinitiated", "brahmana", "brahmin", "brahminical" -> DevoteeStatus.SECOND_INITIATED;
            default -> throw new ImportProblem("Devotee status \"" + v
                    + "\" is not one of: Visitor, Practicing, Shelter, First initiated, Second initiated.");
        };
    }

    private static void put(Map<String, String> map, String key, String value) {
        if (value != null) map.put(key, value);
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    /** A problem with the file or one row, explained for the person importing. */
    static class ImportProblem extends RuntimeException {
        ImportProblem(String message) { super(message); }
    }
}
