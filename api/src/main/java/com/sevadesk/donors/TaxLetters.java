package com.sevadesk.donors;

import com.openhtmltopdf.pdfboxout.PdfRendererBuilder;
import com.sevadesk.contacts.Contact;
import com.sevadesk.contacts.ContactRepository;
import com.sevadesk.platform.Mailer;
import com.sevadesk.platform.Tenant;
import com.sevadesk.platform.TenantContext;
import com.sevadesk.platform.TenantRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.thymeleaf.ITemplateEngine;
import org.thymeleaf.context.Context;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Year-end donation letters: one single-page letter per donor with the total of their donations in a calendar year
 * (tax years are calendar years), the temple's tax statements and the signer's signature. Downloaded as PDF, or emailed to
 * donors who have an email address. Only recorded (not voided) donations to tax-deductible funds are included.
 * In-kind gifts are mentioned without a value, and left out of the total: the temple doesn't put a value on them.
 */
@Service
public class TaxLetters {

    static final String DEFAULT_INTRO = "Thank you for your generous support of {legalName} during {year}. "
            + "This letter is your record of the contributions you made during the year.";
    static final String DEFAULT_TAX_STATUS = "{legalName} is a tax-exempt organization. "
            + "Our federal tax identification number (EIN) is {ein}.";
    static final String DEFAULT_GOODS = "No goods or services were provided in exchange for these contributions.";

    /** What the letter says and who signs it. Blank fields show the defaults. */
    public record Settings(String legalName, String ein, String address, String signerName, String signerTitle,
                           boolean hasSignature, String intro, String taxStatus, String goodsStatement,
                           List<String> missing) {}

    public record SettingsForm(String legalName, String ein, String address, String signerName, String signerTitle,
                               String intro, String taxStatus, String goodsStatement) {}

    /** A donor with donations in the year; emailedAt: when their letter for that year was last emailed. */
    public record Donor(UUID contactId, String name, String email, int gifts, BigDecimal total, Instant emailedAt) {}

    public record Sent(int sent, int skipped, List<String> failed) {}

    /** total: cash contributions of the year; inKindNote: a sentence on in-kind gifts (no value), or null. */
    public record Letter(String name, List<String> addressLines, String greeting, String intro, String total,
                         String inKindNote) {}

    private final JdbcTemplate jdbc;
    private final ContactRepository contacts;
    private final TenantRepository tenants;
    private final ITemplateEngine templates;
    private final Mailer mailer;

    TaxLetters(JdbcTemplate jdbc, ContactRepository contacts, TenantRepository tenants,
               ITemplateEngine templates, Mailer mailer) {
        this.jdbc = jdbc;
        this.contacts = contacts;
        this.tenants = tenants;
        this.templates = templates;
        this.mailer = mailer;
    }

    // ---- settings -------------------------------------------------------------------------------------------------

    public Settings settings() {
        var row = jdbc.queryForList("""
                select legal_name, ein, address, signer_name, signer_title, signature is not null as has_signature,
                       intro, tax_status, goods_statement
                from tax_letter_settings""");
        Map<String, Object> r = row.isEmpty() ? Map.of() : row.get(0);
        Tenant tenant = tenant();
        String legalName = or(str(r.get("legal_name")), tenant.getName());
        String ein = str(r.get("ein"));
        String address = or(str(r.get("address")), siteAddress(tenant));
        String signerName = str(r.get("signer_name"));
        String signerTitle = str(r.get("signer_title"));
        boolean hasSignature = Boolean.TRUE.equals(r.get("has_signature"));
        List<String> missing = new ArrayList<>();
        if (legalName == null) missing.add("legal name");
        if (ein == null) missing.add("EIN");
        if (address == null) missing.add("address");
        if (signerName == null) missing.add("signer's name");
        if (!hasSignature) missing.add("signature");
        return new Settings(legalName, ein, address, signerName, signerTitle, hasSignature,
                or(str(r.get("intro")), DEFAULT_INTRO), or(str(r.get("tax_status")), DEFAULT_TAX_STATUS),
                or(str(r.get("goods_statement")), DEFAULT_GOODS), missing);
    }

    public Settings saveSettings(SettingsForm f) {
        jdbc.update("""
                insert into tax_letter_settings (tenant_id, legal_name, ein, address, signer_name, signer_title,
                                                 intro, tax_status, goods_statement)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?)
                on conflict (tenant_id) do update set legal_name = excluded.legal_name, ein = excluded.ein,
                    address = excluded.address, signer_name = excluded.signer_name, signer_title = excluded.signer_title,
                    intro = excluded.intro, tax_status = excluded.tax_status, goods_statement = excluded.goods_statement,
                    updated_at = now()""",
                TenantContext.require().id(), str(f.legalName()), str(f.ein()), str(f.address()), str(f.signerName()),
                str(f.signerTitle()), str(f.intro()), str(f.taxStatus()), str(f.goodsStatement()));
        return settings();
    }

    public void saveSignature(byte[] image, String contentType) {
        jdbc.update("""
                insert into tax_letter_settings (tenant_id, signature, signature_type) values (?, ?, ?)
                on conflict (tenant_id) do update set signature = excluded.signature,
                    signature_type = excluded.signature_type, updated_at = now()""",
                TenantContext.require().id(), image, contentType);
    }

    /** The signature image and its type, if one was uploaded. */
    public java.util.Optional<Map.Entry<String, byte[]>> signature() {
        return jdbc.query("select signature_type, signature from tax_letter_settings where signature is not null",
                rs -> rs.next() ? java.util.Optional.of(Map.entry(rs.getString(1), rs.getBytes(2))) : java.util.Optional.empty());
    }

    // ---- donors of a year -----------------------------------------------------------------------------------------

    public List<Donor> donors(int year) {
        notArchived(year);
        Instant[] range = range(year);
        return jdbc.query("""
                select c.id, c.first_name, c.last_name, c.email, count(d.id) as gifts,
                       coalesce(sum(d.amount) filter (where d.payment_mode <> 'IN_KIND'), 0) as total,
                       (select max(e.sent_at) from tax_letter_email e where e.contact_id = c.id and e.tax_year = ?) as emailed_at
                from donation d
                join contact c on c.id = d.contact_id
                join fund f on f.id = d.fund_id
                where d.status = 'RECORDED' and f.tax_deductible and d.donated_at >= ? and d.donated_at < ?
                group by c.id, c.first_name, c.last_name, c.email
                order by lower(c.first_name), lower(coalesce(c.last_name, ''))""",
                (rs, i) -> {
                    Timestamp emailed = rs.getTimestamp("emailed_at");
                    String last = rs.getString("last_name");
                    return new Donor(rs.getObject("id", UUID.class),
                            (rs.getString("first_name") + (last == null || last.isBlank() ? "" : " " + last)).strip(),
                            str(rs.getString("email")), rs.getInt("gifts"), rs.getBigDecimal("total"),
                            emailed == null ? null : emailed.toInstant());
                },
                year, Timestamp.from(range[0]), Timestamp.from(range[1]));
    }

    // ---- letters --------------------------------------------------------------------------------------------------

    /** One donor's letter as PDF. */
    public byte[] pdf(int year, UUID contactId) {
        Contact c = contacts.findById(contactId).orElseThrow(() -> new IllegalArgumentException("Unknown contact"));
        Letter letter = letter(year, c, ready());
        if (letter == null) throw new IllegalArgumentException(c.getFullName() + " has no donations in " + year + ".");
        return render(year, List.of(letter));
    }

    /** Every donor's letter in one PDF, for printing. */
    public byte[] pdfAll(int year) {
        Settings s = ready();
        List<Letter> letters = donors(year).stream()
                .map(d -> contacts.findById(d.contactId()).map(c -> letter(year, c, s)).orElse(null))
                .filter(Objects::nonNull).toList();
        if (letters.isEmpty()) throw new IllegalArgumentException("There are no donations in " + year + ".");
        return render(year, letters);
    }

    /** Emails one donor their letter, and records it. */
    public void email(int year, UUID contactId, String by) {
        Contact c = contacts.findById(contactId).orElseThrow(() -> new IllegalArgumentException("Unknown contact"));
        if (str(c.getEmail()) == null) throw new IllegalArgumentException(c.getFullName() + " has no email address.");
        Settings s = ready();
        Letter letter = letter(year, c, s);
        if (letter == null) throw new IllegalArgumentException(c.getFullName() + " has no donations in " + year + ".");
        byte[] pdf = render(year, List.of(letter));
        String text = """
                Dear %s,

                Thank you for your support of %s in %d. Your donation letter for the year is attached; \
                please keep it with your tax records.

                With gratitude,
                %s%s
                %s
                """.formatted(firstName(c), s.legalName(), year, s.signerName(),
                s.signerTitle() == null ? "" : "\n" + s.signerTitle(), s.legalName());
        mailer.sendWithAttachment(Mailer.From.DONATIONS, c.getEmail().strip(), "Your " + year + " donation letter from " + s.legalName(), text,
                "donation-letter-" + year + ".pdf", pdf, "application/pdf");
        jdbc.update("insert into tax_letter_email (tenant_id, contact_id, tax_year, email, sent_by) values (?, ?, ?, ?, ?)",
                TenantContext.require().id(), c.getId(), year, c.getEmail().strip(), by);
    }

    /** Emails every donor with an email address their letter; skips those already emailed unless resend. */
    public Sent emailAll(int year, boolean resend, String by) {
        ready();
        int sent = 0, skipped = 0;
        List<String> failed = new ArrayList<>();
        for (Donor d : donors(year)) {
            if (d.email() == null || (d.emailedAt() != null && !resend)) {
                skipped++;
                continue;
            }
            try {
                email(year, d.contactId(), by);
                sent++;
            } catch (RuntimeException e) {
                failed.add(d.name() + " (" + d.email() + "): " + e.getMessage());
            }
        }
        return new Sent(sent, skipped, failed);
    }

    /** The settings, if letters can be made; otherwise says what to fill in. */
    private Settings ready() {
        Settings s = settings();
        if (!s.missing().isEmpty()) {
            throw new IllegalStateException("Fill in the letter settings first: " + String.join(", ", s.missing()) + ".");
        }
        return s;
    }

    /** Letters need the year's donations; an archived year's are gone (its totals live on as earlier-year totals). */
    private void notArchived(int year) {
        Integer archived = jdbc.queryForObject("select count(*) from donation_archive where year = ?", Integer.class, year);
        if (archived != null && archived > 0) {
            throw new IllegalStateException("The " + year + " donations have been archived, so letters can't be made for "
                    + year + " any more. The details are in that year's archive file.");
        }
    }

    private Letter letter(int year, Contact c, Settings s) {
        notArchived(year);
        Instant[] range = range(year);
        var tenant = TenantContext.require();
        NumberFormat money = NumberFormat.getCurrencyInstance(Locale.US);
        money.setCurrency(Currency.getInstance(tenant.currency()));
        BigDecimal[] total = {BigDecimal.ZERO};
        List<String> inKind = new ArrayList<>();
        int[] gifts = {0};
        jdbc.query("""
                select d.payment_mode, d.amount, d.notes
                from donation d join fund f on f.id = d.fund_id
                where d.contact_id = ? and d.status = 'RECORDED' and f.tax_deductible
                  and d.donated_at >= ? and d.donated_at < ?
                order by d.donated_at""",
                rs -> {
                    gifts[0]++;
                    if ("IN_KIND".equals(rs.getString("payment_mode"))) {
                        String what = str(rs.getString("notes"));
                        inKind.add(what == null ? "" : what);
                    } else {
                        total[0] = total[0].add(rs.getBigDecimal("amount"));
                    }
                },
                c.getId(), Timestamp.from(range[0]), Timestamp.from(range[1]));
        if (gifts[0] == 0) return null;
        return new Letter(c.getFullName(), addressLines(c), "Dear " + firstName(c) + ",",
                fill(s.intro(), s, year), money.format(total[0]), inKindNote(inKind));
    }

    /** "We also gratefully received your non-cash gifts (rice bags; flowers). ..." or null when there were none. */
    private static String inKindNote(List<String> inKind) {
        if (inKind.isEmpty()) return null;
        List<String> what = inKind.stream().filter(w -> !w.isEmpty()).toList();
        return "We also gratefully received your non-cash gift" + (inKind.size() > 1 ? "s" : "")
                + (what.isEmpty() ? "" : " (" + String.join("; ", what) + ")")
                + ". Non-cash gifts are not included in the total above; the temple does not assign them a value.";
    }

    private byte[] render(int year, List<Letter> letters) {
        Settings s = settings();
        var ctx = new Context(Locale.US);
        ctx.setVariable("letters", letters);
        ctx.setVariable("year", year);
        ctx.setVariable("s", s);
        ctx.setVariable("taxStatus", fill(s.taxStatus(), s, year));
        ctx.setVariable("goods", fill(s.goodsStatement(), s, year));
        ctx.setVariable("addressLines", s.address() == null ? List.of() : s.address().lines().map(String::strip)
                .filter(l -> !l.isEmpty()).toList());
        ctx.setVariable("date", LocalDate.now(TenantContext.require().zone())
                .format(DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.US)));
        ctx.setVariable("signature", signature().map(e -> "data:" + e.getKey() + ";base64,"
                + Base64.getEncoder().encodeToString(e.getValue())).orElse(null));
        String html = templates.process("letters/tax-letter", ctx);
        try (var out = new ByteArrayOutputStream()) {
            var pdf = new PdfRendererBuilder();
            pdf.useFastMode();
            pdf.withHtmlContent(html, null);
            pdf.toStream(out);
            pdf.run();
            return out.toByteArray();
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Could not make the PDF: " + e.getMessage(), e);
        }
    }

    // ---- helpers --------------------------------------------------------------------------------------------------

    /** 1 Jan to 1 Jan, in the temple's time zone. */
    private static Instant[] range(int year) {
        var zone = TenantContext.require().zone();
        return new Instant[]{LocalDate.of(year, 1, 1).atStartOfDay(zone).toInstant(),
                LocalDate.of(year + 1, 1, 1).atStartOfDay(zone).toInstant()};
    }

    private static String fill(String text, Settings s, int year) {
        return text.replace("{legalName}", s.legalName() == null ? "" : s.legalName())
                .replace("{ein}", s.ein() == null ? "" : s.ein())
                .replace("{year}", String.valueOf(year));
    }

    private static List<String> addressLines(Contact c) {
        Map<String, Object> f = c.getCustomFields() == null ? Map.of() : c.getCustomFields();
        String cityLine = Stream.of(str(c.getCity()), Stream.of(str(f.get("state")), str(f.get("zip")))
                        .filter(Objects::nonNull).reduce((a, b) -> a + " " + b).orElse(null))
                .filter(Objects::nonNull).reduce((a, b) -> a + ", " + b).orElse(null);
        String country = str(f.get("country"));
        if (country != null && country.toLowerCase(java.util.Locale.ROOT).matches("us|usa|u\\.s\\.a?\\.?|united states( of america)?")) country = null;
        return Stream.of(str(f.get("addressLine1")), str(f.get("addressLine2")), cityLine, country).filter(Objects::nonNull).toList();
    }

    private static String firstName(Contact c) {
        String first = str(c.getFirstName());
        return first == null ? "Friend" : first;
    }

    private Tenant tenant() {
        return tenants.findById(TenantContext.require().id()).orElseThrow();
    }

    /** The address on the temple's website (site settings: contact.address), read as plain data. */
    private static String siteAddress(Tenant t) {
        if (t.getSite() != null && t.getSite().get("contact") instanceof Map<?, ?> contact) {
            return str(contact.get("address"));
        }
        return null;
    }

    private static String or(String value, String fallback) {
        return value != null ? value : str(fallback);
    }

    private static String str(Object o) {
        if (o == null) return null;
        String s = o.toString().strip();
        return s.isEmpty() ? null : s;
    }
}
