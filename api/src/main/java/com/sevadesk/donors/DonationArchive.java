package com.sevadesk.donors;

import com.sevadesk.contacts.Csv;
import com.sevadesk.platform.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Archiving a finished year (administrators): the year's donations are written to a CSV file in the server's backup
 * folder, each donor's total for the year goes into the earlier-years totals (so "Total given" stays the same), and
 * the donations are then deleted. All of it happens in one transaction; the file is removed again if anything fails.
 * The backup service copies each new file, encrypted, to the off-site backup store (infra/backup/archives.sh).
 * Years are calendar years in the temple's time zone, like the year-end tax letters.
 */
@Service
public class DonationArchive {

    private static final Logger log = LoggerFactory.getLogger(DonationArchive.class);
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    /** What archiving a year would do. */
    public record Preview(int year, int donations, int voided, BigDecimal total, int donors, BigDecimal anonymousTotal,
                          int taxLettersEmailed, String archivedFile) {}

    public record Archived(UUID id, int year, int donations, int voided, BigDecimal total, int donors,
                           BigDecimal anonymousTotal, String fileName, boolean fileOnServer, Instant archivedAt,
                           String archivedBy) {}

    private final JdbcTemplate jdbc;
    private final ApplicationEventPublisher events;
    private final Path folder;

    DonationArchive(JdbcTemplate jdbc, ApplicationEventPublisher events,
                    @Value("${sevadesk.archive.dir:${java.io.tmpdir}/sevadesk-archives}") String folder) {
        this.jdbc = jdbc;
        this.events = events;
        this.folder = Path.of(folder);
    }

    public List<Archived> list() {
        return jdbc.query("select * from donation_archive order by year desc", (rs, i) -> {
            String file = rs.getString("file_name");
            return new Archived(rs.getObject("id", UUID.class), rs.getInt("year"), rs.getInt("donations"),
                    rs.getInt("voided"), rs.getBigDecimal("total"), rs.getInt("donors"), rs.getBigDecimal("anonymous_total"),
                    file, Files.isRegularFile(folder.resolve(file)), rs.getTimestamp("archived_at").toInstant(),
                    rs.getString("archived_by"));
        });
    }

    /** Whether a year's donations have been archived (they can't be recorded, edited or put in tax letters then). */
    public boolean isArchived(int year) {
        Integer n = jdbc.queryForObject("select count(*) from donation_archive where year = ?", Integer.class, year);
        return n != null && n > 0;
    }

    @Transactional(readOnly = true)
    public Preview preview(int year) {
        check(year);
        ZoneId zone = TenantContext.require().zone();
        Timestamp from = PriorTotalsImport.start(year, zone), to = PriorTotalsImport.start(year + 1, zone);
        return jdbc.queryForObject("""
                select count(*) filter (where status = 'RECORDED') as donations,
                       count(*) filter (where status <> 'RECORDED') as voided,
                       coalesce(sum(amount) filter (where status = 'RECORDED'), 0) as total,
                       count(distinct contact_id) filter (where status = 'RECORDED') as donors,
                       coalesce(sum(amount) filter (where status = 'RECORDED' and contact_id is null), 0) as anonymous_total,
                       (select count(distinct contact_id) from tax_letter_email where tax_year = ?) as emailed
                from donation where donated_at >= ? and donated_at < ?""",
                (rs, i) -> new Preview(year, rs.getInt("donations"), rs.getInt("voided"), rs.getBigDecimal("total"),
                        rs.getInt("donors"), rs.getBigDecimal("anonymous_total"), rs.getInt("emailed"), null),
                year, from, to);
    }

    /** Archives a year: CSV in the backup folder, totals kept per donor, donations deleted. */
    @Transactional
    public Archived archive(int year, String by) {
        check(year);
        var tenant = TenantContext.require();
        ZoneId zone = tenant.zone();
        Timestamp from = PriorTotalsImport.start(year, zone), to = PriorTotalsImport.start(year + 1, zone);
        Preview p = preview(year);
        if (p.donations() + p.voided() == 0) throw new IllegalArgumentException("There are no donations in " + year + " to archive.");

        String fileName = tenant.slug() + "-donations-" + year + "-archived-"
                + STAMP.format(Instant.now().atZone(zone)) + ".csv";
        // claims the year first, so two archives of the same year can't both run
        UUID id = jdbc.queryForObject("""
                insert into donation_archive (tenant_id, year, donations, voided, total, donors, anonymous_total, file_name, archived_by)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?) returning id""", UUID.class,
                tenant.id(), year, p.donations(), p.voided(), p.total(), p.donors(), p.anonymousTotal(), fileName, by);

        Path file = write(fileName, from, to);
        try {
            int totals = jdbc.update("""
                    insert into donor_year_total (tenant_id, contact_id, year, amount, gifts, source, created_by)
                    select ?, contact_id, ?, sum(amount), count(*), 'ARCHIVE', ?
                    from donation
                    where status = 'RECORDED' and contact_id is not null and donated_at >= ? and donated_at < ?
                    group by contact_id""", tenant.id(), year, by, from, to);
            int deleted = jdbc.update("delete from donation where donated_at >= ? and donated_at < ?", from, to);
            if (deleted != p.donations() + p.voided()) {
                throw new IllegalStateException("Donations changed while archiving " + year + "; nothing was archived. Please try again.");
            }
            log.info("Archived {} donations of {} ({} recorded, {} total, {} donor totals) to {} by {}",
                    deleted, year, p.donations(), p.total(), totals, file, by);
        } catch (RuntimeException e) {
            deleteQuietly(file);
            throw e;
        }
        // the dashboard and donor lists refresh
        events.publishEvent(new DonationRecorded(tenant.id(), id, "archive " + year, p.total(), null, null, "ARCHIVE", true));
        return list().stream().filter(a -> a.id().equals(id)).findFirst().orElseThrow();
    }

    /** The saved CSV of an archived year, or null if the file isn't on this server. */
    public Path file(int year) {
        var a = list().stream().filter(x -> x.year() == year).findFirst()
                .orElseThrow(() -> new IllegalArgumentException(year + " hasn't been archived."));
        Path f = folder.resolve(a.fileName());
        return Files.isRegularFile(f) ? f : null;
    }

    private void check(int year) {
        int thisYear = LocalDate.now(TenantContext.require().zone()).getYear();
        if (year >= thisYear) throw new IllegalArgumentException("Only finished years can be archived; " + year + " isn't over yet.");
        if (year < 1950) throw new IllegalArgumentException("Please choose a year from 1950 on.");
        if (isArchived(year)) throw new IllegalArgumentException(year + " is already archived.");
    }

    /** Writes the year's donations (recorded and voided) to the backup folder; written in full or not at all. */
    private Path write(String fileName, Timestamp from, Timestamp to) {
        ZoneId zone = TenantContext.require().zone();
        StringBuilder csv = new StringBuilder("\uFEFF");
        csv.append(Csv.line(List.of("Receipt no", "Date", "Amount", "Currency", "Fund", "Payment mode", "Reference",
                "Status", "Void reason", "Notes", "Donor name", "Donor email", "Donor phone", "Donor address",
                "Contact id", "Recorded at")));
        jdbc.query("""
                select d.receipt_no, d.donated_at, d.amount, d.currency, f.name as fund, d.payment_mode, d.reference,
                       d.status, d.void_reason, d.notes, d.contact_id, d.created_at,
                       trim(c.first_name || ' ' || coalesce(c.last_name, '')) as donor, c.email, c.phone, c.city,
                       c.custom_fields ->> 'addressLine1' as a1, c.custom_fields ->> 'addressLine2' as a2,
                       c.custom_fields ->> 'state' as st, c.custom_fields ->> 'zip' as zip, c.custom_fields ->> 'country' as country
                from donation d
                join fund f on f.id = d.fund_id
                left join contact c on c.id = d.contact_id
                where d.donated_at >= ? and d.donated_at < ?
                order by d.donated_at, d.receipt_no""", rs -> {
            List<String> address = new ArrayList<>();
            for (String col : List.of("a1", "a2", "city", "st", "zip", "country")) {
                String v = rs.getString(col);
                if (v != null && !v.isBlank()) address.add(v.strip());
            }
            UUID contact = rs.getObject("contact_id", UUID.class);
            csv.append(Csv.line(java.util.Arrays.asList(
                    rs.getString("receipt_no"),
                    LocalDate.ofInstant(rs.getTimestamp("donated_at").toInstant(), zone).toString(),
                    rs.getBigDecimal("amount").toPlainString(), rs.getString("currency"), rs.getString("fund"),
                    rs.getString("payment_mode"), nz(rs.getString("reference")), rs.getString("status"),
                    nz(rs.getString("void_reason")), nz(rs.getString("notes")),
                    contact == null ? "Anonymous" : nz(rs.getString("donor")), nz(rs.getString("email")),
                    nz(rs.getString("phone")), String.join(", ", address), contact == null ? "" : contact.toString(),
                    rs.getTimestamp("created_at").toInstant().toString())));
        }, from, to);
        try {
            Files.createDirectories(folder);
            Path target = folder.resolve(fileName);
            Path tmp = Files.createTempFile(folder, ".archive-", ".tmp");
            Files.writeString(tmp, csv, StandardCharsets.UTF_8);
            return Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            log.error("Could not save the donation archive in {}", folder, e);
            throw new UncheckedIOException("The archive file couldn't be saved on the server, so nothing was archived.", e);
        }
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static void deleteQuietly(Path f) {
        try {
            Files.deleteIfExists(f);
        } catch (IOException ignored) {
            // the database change is rolled back either way
        }
    }
}
