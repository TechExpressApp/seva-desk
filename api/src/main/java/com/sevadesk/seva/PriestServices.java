package com.sevadesk.seva;

import com.sevadesk.contacts.ContactMatcher;
import com.sevadesk.contacts.ContactMatcher.DonorDetails;
import com.sevadesk.payments.CheckoutPaid;
import com.sevadesk.payments.OrderCheckout;
import com.sevadesk.platform.Mailer;
import com.sevadesk.platform.Tenant;
import com.sevadesk.platform.TenantContext;
import com.sevadesk.platform.TenantRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Time;
import java.sql.Timestamp;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Currency;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Priest / Pujari services. The temple lists its services (with a price and where each is performed) and its
 * priests (the services each performs, weekly hours and days off). A website visitor picks a service, a day and a
 * free time and asks for it (no account needed); the request holds the priest's time. Staff confirm it (and may
 * change the priest or the price) and the visitor gets an email with a link to pay by card on Stripe; the payment
 * finalizes the booking. Staff can also decline a request, or cancel a booking (with a refund if it was paid).
 */
@Service
public class PriestServices {

    private static final Logger log = LoggerFactory.getLogger(PriestServices.class);
    static final String KIND = "priest";
    /** Visitors can book from tomorrow up to this many days ahead */
    static final int MAX_DAYS_AHEAD = 180;
    /** Start times are offered every 30 minutes */
    static final int STEP_MINUTES = 30;
    /** Bookings in these states hold the priest's time */
    private static final String HOLDING = "('REQUESTED', 'APPROVED', 'PAID')";
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final Pattern PHONE = Pattern.compile("^\\+?[0-9 ()\\-.]{7,30}$");
    private static final SecureRandom RANDOM = new SecureRandom();

    public enum Place { TEMPLE, HOME, EITHER }

    public enum Status { REQUESTED, APPROVED, PAID, DECLINED, CANCELLED }

    public record PriestService(UUID id, String name, String description, int durationMinutes, BigDecimal price,
                                Place place, boolean active, int sortOrder) {
        public boolean atTemple() { return place != Place.HOME; }
        public boolean atHome() { return place != Place.TEMPLE; }
        /** "45 minutes", "1 hour", "1 hour 30 minutes", "2 hours" */
        public String durationText() {
            int h = durationMinutes / 60, m = durationMinutes % 60;
            String hours = h == 0 ? "" : h + (h == 1 ? " hour" : " hours");
            String minutes = m == 0 ? "" : m + " minutes";
            return (hours + " " + minutes).strip();
        }
        /** Where it is performed, for the website */
        public String placeText() {
            return switch (place) {
                case TEMPLE -> "At the temple";
                case HOME -> "At your home";
                case EITHER -> "At the temple or your home";
            };
        }
    }

    public record ServiceForm(String name, String description, Integer durationMinutes, BigDecimal price, Place place,
                              Boolean active, Integer sortOrder) {}

    /** weekday: 1 = Monday ... 7 = Sunday */
    public record Hours(int weekday, LocalTime starts, LocalTime ends) {}

    public record TimeOff(LocalDate from, LocalDate to, String note) {}

    /** serviceIds empty: performs every service */
    public record Priest(UUID id, String name, String phone, String email, String languages, String about, boolean active,
                         List<UUID> serviceIds, List<Hours> hours, List<TimeOff> timeOff) {}

    public record PriestForm(String name, String phone, String email, String languages, String about, Boolean active,
                             List<UUID> serviceIds, List<Hours> hours, List<TimeOff> timeOff) {}

    /** A start time on a day, and the priests free for the whole service then */
    public record Slot(LocalTime starts, LocalTime ends, List<UUID> priestIds) {}

    public record Request(UUID serviceId, UUID priestId, LocalDate date, LocalTime starts, Place place, String address,
                          String name, String email, String phone, String gotra, String nakshatra, String note) {}

    public record Booking(UUID id, UUID serviceId, String serviceName, UUID priestId, String priestName, UUID contactId,
                          String name, String email, String phone, LocalDate date, LocalTime starts, LocalTime ends,
                          Place place, String address, String gotra, String nakshatra, String note, BigDecimal amount,
                          Status status, String staffNote, Instant paidAt, BigDecimal refunded, Instant createdAt) {}

    private final JdbcTemplate jdbc;
    private final ContactMatcher contacts;
    private final TenantRepository tenants;
    private final OrderCheckout checkout;
    private final Mailer mailer;
    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    PriestServices(JdbcTemplate jdbc, ContactMatcher contacts, TenantRepository tenants, OrderCheckout checkout,
                   Mailer mailer) {
        this.jdbc = jdbc;
        this.contacts = contacts;
        this.tenants = tenants;
        this.checkout = checkout;
        this.mailer = mailer;
    }

    public boolean paymentsEnabled() {
        return checkout.enabled();
    }

    // ---- services -------------------------------------------------------------------------------------------------

    public List<PriestService> services(boolean activeOnly) {
        return jdbc.query("select * from priest_service" + (activeOnly ? " where active" : "")
                + " order by sort_order, lower(name)", (rs, i) -> service(rs));
    }

    public PriestService service(UUID id) {
        var list = jdbc.query("select * from priest_service where id = ?", (rs, i) -> service(rs), id);
        if (list.isEmpty()) throw new IllegalArgumentException("That service doesn't exist.");
        return list.get(0);
    }

    @Transactional
    public PriestService saveService(UUID id, ServiceForm f) {
        String name = required(f.name(), "Give the service a name.");
        int minutes = f.durationMinutes() == null ? 60 : f.durationMinutes();
        if (minutes < 15 || minutes > 720) throw new IllegalArgumentException("A service lasts 15 minutes to 12 hours.");
        if (f.price() == null || f.price().signum() < 0) throw new IllegalArgumentException("Give a price (0 or more).");
        Place place = f.place() == null ? Place.EITHER : f.place();
        boolean active = f.active() == null || f.active();
        int sort = f.sortOrder() == null ? 0 : f.sortOrder();
        if (id == null) {
            id = jdbc.queryForObject("""
                    insert into priest_service (tenant_id, name, description, duration_minutes, price, place, active, sort_order)
                    values (?, ?, ?, ?, ?, ?, ?, ?) returning id""", UUID.class, TenantContext.require().id(), name,
                    blank(f.description()), minutes, f.price(), place.name(), active, sort);
        } else if (jdbc.update("""
                update priest_service set name = ?, description = ?, duration_minutes = ?, price = ?, place = ?, active = ?,
                       sort_order = ?, updated_at = now() where id = ?""", name, blank(f.description()), minutes, f.price(),
                place.name(), active, sort, id) == 0) {
            throw new IllegalArgumentException("That service doesn't exist.");
        }
        return service(id);
    }

    /** Deletes a service nobody has booked; one that has bookings can only be hidden (made inactive). */
    @Transactional
    public void deleteService(UUID id) {
        Integer used = jdbc.queryForObject("select count(*) from priest_booking where service_id = ?", Integer.class, id);
        if (used != null && used > 0) {
            throw new IllegalArgumentException("This service has bookings, so it can't be deleted. Untick \"Offered\" to hide it instead.");
        }
        jdbc.update("delete from priest_service where id = ?", id);
    }

    // ---- priests --------------------------------------------------------------------------------------------------

    public List<Priest> priests(boolean activeOnly) {
        List<Priest> base = jdbc.query("select * from priest" + (activeOnly ? " where active" : "") + " order by lower(name)",
                (rs, i) -> new Priest(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("phone"),
                        rs.getString("email"), rs.getString("languages"), rs.getString("about"), rs.getBoolean("active"),
                        List.of(), List.of(), List.of()));
        if (base.isEmpty()) return base;
        Map<UUID, List<UUID>> skills = new java.util.HashMap<>();
        jdbc.query("select priest_id, service_id from priest_skill", rs -> {
            skills.computeIfAbsent(rs.getObject(1, UUID.class), k -> new ArrayList<>()).add(rs.getObject(2, UUID.class));
        });
        Map<UUID, List<Hours>> hours = new java.util.HashMap<>();
        jdbc.query("select priest_id, weekday, starts, ends from priest_hours order by weekday, starts", rs -> {
            hours.computeIfAbsent(rs.getObject(1, UUID.class), k -> new ArrayList<>())
                    .add(new Hours(rs.getInt(2), rs.getTime(3).toLocalTime(), rs.getTime(4).toLocalTime()));
        });
        Map<UUID, List<TimeOff>> off = new java.util.HashMap<>();
        jdbc.query("select priest_id, from_date, to_date, note from priest_time_off where to_date >= ? order by from_date", rs -> {
            off.computeIfAbsent(rs.getObject(1, UUID.class), k -> new ArrayList<>())
                    .add(new TimeOff(rs.getDate(2).toLocalDate(), rs.getDate(3).toLocalDate(), rs.getString(4)));
        }, Date.valueOf(today()));
        return base.stream().map(p -> new Priest(p.id(), p.name(), p.phone(), p.email(), p.languages(), p.about(), p.active(),
                List.copyOf(skills.getOrDefault(p.id(), List.of())), List.copyOf(hours.getOrDefault(p.id(), List.of())),
                List.copyOf(off.getOrDefault(p.id(), List.of())))).toList();
    }

    public Priest priest(UUID id) {
        return priests(false).stream().filter(p -> p.id().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("That priest doesn't exist."));
    }

    /** Saves a priest with their services, weekly hours and days off (each list replaces what was there). */
    @Transactional
    public Priest savePriest(UUID id, PriestForm f) {
        String name = required(f.name(), "Give the priest's name.");
        String email = blank(f.email());
        if (email != null && !EMAIL.matcher(email).matches()) throw new IllegalArgumentException("That email address doesn't look right.");
        boolean active = f.active() == null || f.active();
        List<Hours> hours = f.hours() == null ? List.of() : f.hours();
        for (Hours h : hours) {
            if (h.weekday() < 1 || h.weekday() > 7 || h.starts() == null || h.ends() == null) {
                throw new IllegalArgumentException("Each time slot needs a day, a start and an end.");
            }
            if (!h.ends().isAfter(h.starts())) throw new IllegalArgumentException("Each time slot must end after it starts.");
        }
        List<TimeOff> off = f.timeOff() == null ? List.of() : f.timeOff();
        for (TimeOff t : off) {
            if (t.from() == null || t.to() == null || t.to().isBefore(t.from())) {
                throw new IllegalArgumentException("Each day off needs a first and last day (the last on or after the first).");
            }
        }
        UUID tenant = TenantContext.require().id();
        if (id == null) {
            id = jdbc.queryForObject("""
                    insert into priest (tenant_id, name, phone, email, languages, about, active)
                    values (?, ?, ?, ?, ?, ?, ?) returning id""", UUID.class, tenant, name, blank(f.phone()), email,
                    blank(f.languages()), blank(f.about()), active);
        } else if (jdbc.update("""
                update priest set name = ?, phone = ?, email = ?, languages = ?, about = ?, active = ?, updated_at = now()
                where id = ?""", name, blank(f.phone()), email, blank(f.languages()), blank(f.about()), active, id) == 0) {
            throw new IllegalArgumentException("That priest doesn't exist.");
        }
        jdbc.update("delete from priest_skill where priest_id = ?", id);
        for (UUID s : new LinkedHashSet<>(f.serviceIds() == null ? List.<UUID>of() : f.serviceIds())) {
            service(s);                                                 // must exist
            jdbc.update("insert into priest_skill (tenant_id, priest_id, service_id) values (?, ?, ?)", tenant, id, s);
        }
        jdbc.update("delete from priest_hours where priest_id = ?", id);
        for (Hours h : hours) {
            jdbc.update("insert into priest_hours (tenant_id, priest_id, weekday, starts, ends) values (?, ?, ?, ?, ?)",
                    tenant, id, h.weekday(), Time.valueOf(h.starts()), Time.valueOf(h.ends()));
        }
        jdbc.update("delete from priest_time_off where priest_id = ?", id);
        for (TimeOff t : off) {
            jdbc.update("insert into priest_time_off (tenant_id, priest_id, from_date, to_date, note) values (?, ?, ?, ?, ?)",
                    tenant, id, Date.valueOf(t.from()), Date.valueOf(t.to()), blank(t.note()));
        }
        return priest(id);
    }

    @Transactional
    public void deletePriest(UUID id) {
        Integer used = jdbc.queryForObject("select count(*) from priest_booking where priest_id = ?", Integer.class, id);
        if (used != null && used > 0) {
            throw new IllegalArgumentException("This priest has bookings, so they can't be deleted. Untick \"Taking bookings\" instead.");
        }
        jdbc.update("delete from priest where id = ?", id);
    }

    // ---- availability ---------------------------------------------------------------------------------------------

    /** The first and last day a visitor can choose */
    public LocalDate firstBookableDay() {
        return today().plusDays(1);
    }

    public LocalDate lastBookableDay() {
        return today().plusDays(MAX_DAYS_AHEAD);
    }

    /**
     * Start times on a day when at least one priest who performs the service is free for its whole length (within
     * their weekly hours, not on a day off, and not holding another booking). priestId: only that priest.
     */
    public List<Slot> slots(UUID serviceId, LocalDate date, UUID priestId) {
        return slots(service(serviceId), date, priestId, null);
    }

    private List<Slot> slots(PriestService s, LocalDate date, UUID priestId, UUID ignoreBooking) {
        if (date == null || date.isBefore(firstBookableDay()) || date.isAfter(lastBookableDay())) return List.of();
        int weekday = date.getDayOfWeek().getValue();
        TreeMap<LocalTime, List<UUID>> free = new TreeMap<>();
        for (Priest p : priests(true)) {
            if (priestId != null && !priestId.equals(p.id())) continue;
            if (!p.serviceIds().isEmpty() && !p.serviceIds().contains(s.id())) continue;
            if (p.timeOff().stream().anyMatch(t -> !date.isBefore(t.from()) && !date.isAfter(t.to()))) continue;
            List<LocalTime[]> busy = busy(p.id(), date, ignoreBooking);
            for (Hours h : p.hours()) {
                if (h.weekday() != weekday) continue;
                for (LocalTime t = h.starts(); !t.plusMinutes(s.durationMinutes()).isAfter(h.ends())
                        && !t.plusMinutes(s.durationMinutes()).isBefore(t); t = t.plusMinutes(STEP_MINUTES)) {
                    LocalTime start = t, end = t.plusMinutes(s.durationMinutes());
                    if (busy.stream().noneMatch(b -> start.isBefore(b[1]) && end.isAfter(b[0]))) {
                        free.computeIfAbsent(start, k -> new ArrayList<>()).add(p.id());
                    }
                    if (t.plusMinutes(STEP_MINUTES).isBefore(t)) break;          // past midnight
                }
            }
        }
        List<Slot> out = new ArrayList<>();
        free.forEach((start, ids) -> out.add(new Slot(start, start.plusMinutes(s.durationMinutes()), List.copyOf(new LinkedHashSet<>(ids)))));
        return out;
    }

    private List<LocalTime[]> busy(UUID priestId, LocalDate date, UUID ignoreBooking) {
        return jdbc.query("select starts, ends from priest_booking where priest_id = ? and booking_date = ? and status in "
                        + HOLDING + " and id <> coalesce(?, '00000000-0000-0000-0000-000000000000'::uuid)",
                (rs, i) -> new LocalTime[]{rs.getTime(1).toLocalTime(), rs.getTime(2).toLocalTime()},
                priestId, Date.valueOf(date), ignoreBooking);
    }

    // ---- the visitor ----------------------------------------------------------------------------------------------

    /** A website visitor asks for a service at a free time; it holds that priest's time until staff decide. */
    @Transactional
    public Booking request(Request r) {
        if (r.serviceId() == null) throw new IllegalArgumentException("Choose a service.");
        PriestService s = service(r.serviceId());
        if (!s.active()) throw new IllegalArgumentException("That service isn't offered at the moment.");
        String name = required(r.name(), "Please give your full name.");
        String email = required(r.email(), "Please give your email address, so we can confirm your booking.");
        if (!EMAIL.matcher(email).matches()) throw new IllegalArgumentException("That email address doesn't look right.");
        String phone = required(r.phone(), "Please give a phone number.");
        if (!PHONE.matcher(phone).matches()) throw new IllegalArgumentException("That phone number doesn't look right.");
        if (r.date() == null || r.starts() == null) throw new IllegalArgumentException("Choose a day and a time.");
        if (r.date().isBefore(firstBookableDay()) || r.date().isAfter(lastBookableDay())) {
            throw new IllegalArgumentException("Choose a day from tomorrow up to " + MAX_DAYS_AHEAD + " days ahead.");
        }
        Place place = r.place() == null ? (s.place() == Place.EITHER ? null : s.place()) : r.place();
        if (place == null || place == Place.EITHER) throw new IllegalArgumentException("Choose where the service should be performed.");
        if (place == Place.HOME && !s.atHome()) throw new IllegalArgumentException(s.name() + " is performed only at the temple.");
        if (place == Place.TEMPLE && !s.atTemple()) throw new IllegalArgumentException(s.name() + " is performed only at your home.");
        String address = blank(r.address());
        if (place == Place.HOME && address == null) throw new IllegalArgumentException("Please give the address where the service should be performed.");

        // lock the priests, so two visitors can't take the same time
        jdbc.query("select id from priest where active for update", rs -> {});
        Slot slot = slots(s, r.date(), r.priestId(), null).stream().filter(x -> x.starts().equals(r.starts())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Sorry, that time is no longer free. Please choose another."));
        UUID priest = slot.priestIds().get(0);

        UUID contactId = contacts.findOrCreate(DonorDetails.fromFullName(name, email, phone), "Priest service booking")
                .map(m -> m.contact().getId()).orElse(null);
        entityManager.flush();                                        // the contact row must exist for the insert below
        UUID id = jdbc.queryForObject("""
                insert into priest_booking (tenant_id, service_id, priest_id, contact_id, service_name, name, email, phone,
                                            booking_date, starts, ends, place, address, gotra, nakshatra, note, amount, access_key)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) returning id""", UUID.class,
                TenantContext.require().id(), s.id(), priest, contactId, s.name(), name, email.toLowerCase(Locale.ROOT), phone,
                Date.valueOf(r.date()), Time.valueOf(slot.starts()), Time.valueOf(slot.ends()), place.name(),
                place == Place.HOME ? address : null, blank(r.gotra()), blank(r.nakshatra()), blank(r.note()), s.price(), newKey());
        Booking b = booking(id);
        mailTo(b, "Request received: " + b.serviceName() + ", " + when(b),
                "Thank you for your request:\n\n" + summary(b)
                        + "\n\nThe temple will confirm it shortly. Once confirmed, you'll get an email with a link to pay "
                        + money(b.amount()) + " by card, which completes your booking.");
        notifyTemple("New priest service request: " + b.serviceName() + ", " + when(b),
                "A new priest service request is waiting for confirmation:\n\n" + summary(b) + "\n" + who(b)
                        + "\n\nConfirm or decline it in SevaDesk: Admin > Priest / Pujari service.");
        return b;
    }

    /** A booking for its visitor, who has no account: the key from their email link must match. */
    public Booking forVisitor(UUID id, String key) {
        String stored;
        try {
            stored = jdbc.queryForObject("select access_key from priest_booking where id = ?", String.class, id);
        } catch (org.springframework.dao.EmptyResultDataAccessException e) {
            stored = null;
        }
        if (stored == null || key == null || !MessageDigest.isEqual(stored.getBytes(StandardCharsets.UTF_8),
                key.getBytes(StandardCharsets.UTF_8))) {
            throw new IllegalArgumentException("That link isn't valid. Please use the link in your email.");
        }
        return booking(id);
    }

    /** The key in the visitor's links (only for the website's redirect after they ask). */
    public String accessKey(UUID id) {
        return jdbc.queryForObject("select access_key from priest_booking where id = ?", String.class, id);
    }

    /** Opens Stripe for a confirmed booking. @return the Stripe page to send the visitor to */
    @Transactional
    public String pay(UUID id, String key, String baseUrl) {
        Booking b = forVisitor(id, key);
        if (b.status() == Status.PAID) throw new IllegalArgumentException("This booking is already paid.");
        if (b.status() != Status.APPROVED) throw new IllegalArgumentException("This booking is waiting for the temple's confirmation.");
        if (b.date().isBefore(today())) throw new IllegalArgumentException("The date of this booking has passed.");
        String link = baseUrl + "/priest-services/booking/" + id + "?key=" + key;
        var started = checkout.start(new OrderCheckout.Payment(KIND, id.toString(), b.serviceName() + ", " + when(b),
                List.of(new OrderCheckout.Line(b.serviceName() + " (" + when(b) + ")", b.amount(), 1)),
                BigDecimal.ZERO, null, b.email(), link + "&paid=1", link));
        jdbc.update("update priest_booking set checkout_session = ?, updated_at = now() where id = ?", started.sessionId(), id);
        return started.url();
    }

    /** Stripe's webhook: the booking is paid, which finalizes it. Repeat deliveries do nothing. */
    @EventListener
    @Transactional
    public void onPaid(CheckoutPaid paid) {
        if (!KIND.equals(paid.kind())) return;
        UUID id;
        try {
            id = UUID.fromString(paid.reference());
        } catch (IllegalArgumentException e) {
            log.warn("Stripe payment for an unknown priest service booking '{}'", paid.reference());
            return;
        }
        int n = jdbc.update("""
                update priest_booking set status = 'PAID', paid_at = ?, payment_intent = ?, checkout_session = ?, updated_at = now()
                where id = ? and status in ('APPROVED', 'REQUESTED')""",
                Timestamp.from(paid.paidAt()), paid.paymentReference(), paid.sessionId(), id);
        if (n == 0) {
            log.info("Stripe payment for priest service booking {} that is not awaiting payment (repeat delivery?)", id);
            return;
        }
        finalized(booking(id), "Thank you, your payment of " + money(booking(id).amount()) + " was received.");
    }

    // ---- staff ----------------------------------------------------------------------------------------------------

    /** status null: all from that day on; requests waiting for confirmation first, then by date and time. */
    public List<Booking> bookings(Status status, LocalDate from) {
        return jdbc.query(select() + " where (?::varchar is null or b.status = ?) and b.booking_date >= ?"
                        + " order by (b.status = 'REQUESTED') desc, b.booking_date, b.starts limit 500",
                (rs, i) -> booking(rs), status == null ? null : status.name(), status == null ? null : status.name(),
                Date.valueOf(from));
    }

    /**
     * Confirms a request. priestId: another priest (must be free then) or null to keep; amount: a new price or null to
     * keep. The visitor gets an email with a link to pay; with nothing to pay the booking is final at once.
     */
    @Transactional
    public Booking approve(UUID id, UUID priestId, BigDecimal amount, String note, String by, String baseUrl) {
        Booking b = booking(id);
        if (b.status() != Status.REQUESTED) throw new IllegalArgumentException("This booking was already " + b.status().name().toLowerCase(Locale.ROOT) + ".");
        if (amount != null && amount.signum() < 0) throw new IllegalArgumentException("The price can't be negative.");
        UUID priest = priestId == null ? b.priestId() : priestId;
        if (priest == null) throw new IllegalArgumentException("Choose the priest who will perform it.");
        if (!priest.equals(b.priestId())) {
            Priest p = priest(priest);
            if (!p.active()) throw new IllegalArgumentException(p.name() + " isn't taking bookings.");
            boolean clash = busy(priest, b.date(), id).stream().anyMatch(x -> b.starts().isBefore(x[1]) && b.ends().isAfter(x[0]));
            if (clash) throw new IllegalArgumentException(p.name() + " already has a booking at that time.");
        }
        BigDecimal price = amount == null ? b.amount() : amount;
        boolean free = price.signum() == 0;
        jdbc.update("""
                update priest_booking set status = ?, priest_id = ?, amount = ?, staff_note = ?, decided_by = ?, updated_at = now()
                where id = ?""", free ? "PAID" : "APPROVED", priest, price, blank(note), by, id);
        Booking done = booking(id);
        if (free) {
            finalized(done, "There is nothing to pay." + (blank(note) == null ? "" : "\n\nNote from the temple: " + note.strip()));
            return done;
        }
        String key = jdbc.queryForObject("select access_key from priest_booking where id = ?", String.class, id);
        mailTo(done, "Confirmed: please pay to complete your booking, " + done.serviceName(),
                "Good news: the temple has confirmed your request.\n\n" + summary(done)
                        + (blank(note) == null ? "" : "\n\nNote from the temple: " + note.strip())
                        + "\n\nPlease pay " + money(done.amount()) + " by card to complete your booking:\n"
                        + baseUrl + "/priest-services/booking/" + id + "?key=" + key
                        + "\n\nThe time is held for you until you pay.");
        return done;
    }

    @Transactional
    public Booking decline(UUID id, String reason, String by) {
        Booking b = booking(id);
        if (b.status() != Status.REQUESTED) throw new IllegalArgumentException("Only a request waiting for confirmation can be declined.");
        jdbc.update("update priest_booking set status = 'DECLINED', staff_note = ?, decided_by = ?, updated_at = now() where id = ?",
                blank(reason), by, id);
        Booking done = booking(id);
        mailTo(done, "Your request: " + done.serviceName() + ", " + when(done),
                "We're sorry, the temple can't offer this service at the time you asked for:\n\n" + summary(done)
                        + (blank(reason) == null ? "" : "\n\nReason: " + reason.strip())
                        + "\n\nPlease contact the temple, or choose another time on our website.");
        return done;
    }

    /** Cancels an open or paid booking; refund (0 up to the amount paid) goes back on Stripe first. */
    @Transactional
    public Booking cancel(UUID id, String reason, BigDecimal refund, String by) {
        Booking b = booking(id);
        if (b.status() == Status.DECLINED || b.status() == Status.CANCELLED) throw new IllegalArgumentException("This booking is already closed.");
        BigDecimal back = refund == null ? BigDecimal.ZERO : refund;
        if (back.signum() > 0) {
            if (b.status() != Status.PAID || b.paidAt() == null) throw new IllegalArgumentException("Nothing was paid for this booking, so there is nothing to refund.");
            if (back.compareTo(b.amount()) > 0) throw new IllegalArgumentException("The refund can't be more than the " + money(b.amount()) + " paid.");
            String intent = jdbc.queryForObject("select payment_intent from priest_booking where id = ?", String.class, id);
            if (intent == null) throw new IllegalStateException("The Stripe payment for this booking wasn't recorded; refund it in Stripe.");
            checkout.refund(intent, back);
        }
        jdbc.update("""
                update priest_booking set status = 'CANCELLED', staff_note = ?, refunded = ?, decided_by = ?, updated_at = now()
                where id = ?""", blank(reason), back, by, id);
        Booking done = booking(id);
        mailTo(done, "Booking cancelled: " + done.serviceName() + ", " + when(done),
                "Your booking has been cancelled:\n\n" + summary(done)
                        + (blank(reason) == null ? "" : "\n\nReason: " + reason.strip())
                        + (back.signum() > 0 ? "\n\nA refund of " + money(back) + " is on its way to your card; it may take 5 to 10 days to appear." : "")
                        + "\n\nPlease contact the temple if you have questions.");
        return done;
    }

    // ---- helpers --------------------------------------------------------------------------------------------------

    /** The booking is final: the visitor, the priest and the temple are told. */
    private void finalized(Booking b, String opening) {
        mailTo(b, "Booking confirmed: " + b.serviceName() + ", " + when(b),
                opening + " Your booking is complete:\n\n" + summary(b)
                        + (b.place() == Place.TEMPLE ? "\n\nPlease arrive a few minutes early at the temple." : "")
                        + "\n\nIf anything changes, please contact the temple.");
        String priestEmail = b.priestId() == null ? null
                : jdbc.queryForObject("select email from priest where id = ?", String.class, b.priestId());
        String details = summary(b) + "\n" + who(b) + (b.gotra() == null ? "" : "\nGotra: " + b.gotra())
                + (b.nakshatra() == null ? "" : "\nNakshatra: " + b.nakshatra()) + (b.note() == null ? "" : "\nNote: " + b.note());
        if (priestEmail != null && !priestEmail.isBlank()) {
            mailer.send(priestEmail.strip(), "New booking: " + b.serviceName() + ", " + when(b) + " (" + tenant().getName() + ")",
                    "Hare Krishna,\n\nA booking for you is confirmed and paid:\n\n" + details + "\n\n-- SevaDesk, " + tenant().getName() + "\n");
        }
        notifyTemple("Priest service booked and paid: " + b.serviceName() + ", " + when(b),
                "This booking is confirmed and paid:\n\n" + details);
    }

    private String summary(Booking b) {
        return "Service: " + b.serviceName() + "\nWhen: " + when(b)
                + (b.priestName() == null ? "" : "\nPriest: " + b.priestName())
                + "\nWhere: " + (b.place() == Place.HOME ? "At " + b.address() : "At the temple")
                + "\nAmount: " + money(b.amount());
    }

    private static String who(Booking b) {
        return "Devotee: " + b.name() + " (" + b.email() + ", " + b.phone() + ")";
    }

    public static String when(Booking b) {
        var day = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", Locale.US);
        var time = DateTimeFormatter.ofPattern("h:mm a", Locale.US);
        return day.format(b.date()) + ", " + time.format(b.starts()) + " to " + time.format(b.ends());
    }

    private void mailTo(Booking b, String subject, String body) {
        String temple = tenant().getName();
        String first = b.name().strip().split("\\s+")[0];
        mailer.send(b.email(), subject + " (" + temple + ")",
                "Hare Krishna " + first + ",\n\n" + body + "\n\nHare Krishna,\n" + temple + "\n");
    }

    private void notifyTemple(String subject, String body) {
        String notify = tenant().getNotificationEmail();
        if (notify != null && !notify.isBlank()) {
            mailer.send(notify.strip(), subject, body + "\n\n-- SevaDesk, " + tenant().getName() + "\n");
        }
    }

    private Tenant tenant() {
        return tenants.findById(TenantContext.require().id()).orElseThrow();
    }

    public String money(BigDecimal amount) {
        var f = NumberFormat.getCurrencyInstance(Locale.US);
        f.setCurrency(Currency.getInstance(TenantContext.require().currency()));
        return f.format(amount);
    }

    private LocalDate today() {
        return LocalDate.now(TenantContext.require().zone());
    }

    private static String newKey() {
        byte[] b = new byte[24];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static String select() {
        return "select b.*, p.name as priest_name from priest_booking b left join priest p on p.id = b.priest_id";
    }

    public Booking booking(UUID id) {
        var list = jdbc.query(select() + " where b.id = ?", (rs, i) -> booking(rs), id);
        if (list.isEmpty()) throw new IllegalArgumentException("That booking doesn't exist.");
        return list.get(0);
    }

    private static Booking booking(ResultSet rs) throws SQLException {
        Timestamp paid = rs.getTimestamp("paid_at");
        return new Booking(rs.getObject("id", UUID.class), rs.getObject("service_id", UUID.class), rs.getString("service_name"),
                rs.getObject("priest_id", UUID.class), rs.getString("priest_name"), rs.getObject("contact_id", UUID.class),
                rs.getString("name"), rs.getString("email"), rs.getString("phone"), rs.getDate("booking_date").toLocalDate(),
                rs.getTime("starts").toLocalTime(), rs.getTime("ends").toLocalTime(), Place.valueOf(rs.getString("place")),
                rs.getString("address"), rs.getString("gotra"), rs.getString("nakshatra"), rs.getString("note"),
                rs.getBigDecimal("amount"), Status.valueOf(rs.getString("status")), rs.getString("staff_note"),
                paid == null ? null : paid.toInstant(), rs.getBigDecimal("refunded"), rs.getTimestamp("created_at").toInstant());
    }

    private static PriestService service(ResultSet rs) throws SQLException {
        return new PriestService(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("description"),
                rs.getInt("duration_minutes"), rs.getBigDecimal("price"), Place.valueOf(rs.getString("place")),
                rs.getBoolean("active"), rs.getInt("sort_order"));
    }

    private static String required(String s, String message) {
        String v = blank(s);
        if (v == null) throw new IllegalArgumentException(message);
        return v;
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    /** Weekday names for the website, Monday first */
    public static final List<String> WEEKDAYS = List.of("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday");

    /** "Mon 9:00 AM – 1:00 PM, 4:00 – 7:00 PM; Sat …" for the website */
    public static List<String> hoursText(Priest p) {
        var time = DateTimeFormatter.ofPattern("h:mm a", Locale.US);
        List<String> out = new ArrayList<>();
        for (int d = 1; d <= 7; d++) {
            int day = d;
            List<String> ranges = p.hours().stream().filter(h -> h.weekday() == day)
                    .map(h -> time.format(h.starts()) + " – " + time.format(h.ends())).toList();
            if (!ranges.isEmpty()) out.add(WEEKDAYS.get(d - 1).substring(0, 3) + ": " + String.join(", ", ranges));
        }
        return out;
    }

    static Set<Status> open() {
        return Set.of(Status.REQUESTED, Status.APPROVED, Status.PAID);
    }
}
