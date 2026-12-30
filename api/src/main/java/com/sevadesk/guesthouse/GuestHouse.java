package com.sevadesk.guesthouse;

import com.sevadesk.contacts.Contact;
import com.sevadesk.contacts.ContactMatcher;
import com.sevadesk.contacts.ContactRepository;
import com.sevadesk.payments.CheckoutPaid;
import com.sevadesk.payments.OrderCheckout;
import com.sevadesk.platform.AppUserRepository;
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

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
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
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Currency;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The guest house. Signed-in devotees request a room for some nights; staff approve (or reject); the devotee then pays
 * the full amount on Stripe and the booking is confirmed. Staff can cancel a booking and refund all or part of it on
 * Stripe. Requested, approved and confirmed bookings all hold their nights, so a room is never given twice. A
 * confirmed guest gets the check-in instructions when they pay and again at 6 AM the day before they arrive.
 * Visitors to the website can also request a room without an account ({@link #requestAsVisitor}); they get a private
 * link (with an access key) to their booking page, where they pay once it is approved.
 */
@Service
public class GuestHouse {

    private static final Logger log = LoggerFactory.getLogger(GuestHouse.class);
    static final String KIND = "guesthouse";
    static final int MAX_NIGHTS = 30;
    static final int MAX_DAYS_AHEAD = 365;
    /** Bookings in these states hold the room's nights */
    private static final String HOLDING = "('REQUESTED', 'APPROVED', 'CONFIRMED')";
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final Pattern PHONE = Pattern.compile("^\\+?[0-9 ()\\-.]{7,30}$");
    private static final SecureRandom RANDOM = new SecureRandom();

    public enum Status { REQUESTED, APPROVED, CONFIRMED, REJECTED, CANCELLED }

    public record Room(UUID id, String name, String description, BigDecimal pricePerNight, int maxGuests,
                       String instructions, boolean active) {}

    public record RoomForm(String name, String description, BigDecimal pricePerNight, int maxGuests,
                           String instructions, boolean active) {}

    public record Settings(String instructions, LocalTime checkInTime, LocalTime checkOutTime) {}

    public record Booking(UUID id, UUID roomId, String roomName, UUID contactId, String email, String guestName,
                          String phone, int guests, LocalDate checkIn, LocalDate checkOut, int nights,
                          BigDecimal amount, Status status, String guestNote, String staffNote, Instant paidAt,
                          BigDecimal refunded, Instant createdAt) {}

    public record Request(UUID roomId, LocalDate checkIn, LocalDate checkOut, int guests, String phone, String note) {}

    /** A request from the website, by someone without an account. */
    public record VisitorRequest(UUID roomId, LocalDate checkIn, LocalDate checkOut, int guests, String name,
                                 String email, String phone, String note) {}

    /** The nights each room is taken in a date range (a night = the date the guest sleeps there). */
    public record Availability(LocalDate from, LocalDate to, Map<UUID, List<LocalDate>> taken) {}

    private final JdbcTemplate jdbc;
    private final ContactRepository contacts;
    private final AppUserRepository users;
    private final TenantRepository tenants;
    private final OrderCheckout checkout;
    private final Mailer mailer;
    private final ContactMatcher matcher;
    @PersistenceContext
    private EntityManager entityManager;

    GuestHouse(JdbcTemplate jdbc, ContactRepository contacts, AppUserRepository users, TenantRepository tenants,
               OrderCheckout checkout, Mailer mailer, ContactMatcher matcher) {
        this.matcher = matcher;
        this.jdbc = jdbc;
        this.contacts = contacts;
        this.users = users;
        this.tenants = tenants;
        this.checkout = checkout;
        this.mailer = mailer;
    }

    // ---- rooms and settings ---------------------------------------------------------------------------------------

    public List<Room> rooms(boolean activeOnly) {
        return jdbc.query("select * from guest_room" + (activeOnly ? " where active" : "") + " order by lower(name)",
                (rs, i) -> room(rs));
    }

    @Transactional
    public Room saveRoom(UUID id, RoomForm f) {
        if (f.name() == null || f.name().isBlank()) throw new IllegalArgumentException("Give the room a name.");
        if (f.pricePerNight() == null || f.pricePerNight().signum() < 0) throw new IllegalArgumentException("Enter the price per night.");
        if (f.maxGuests() < 1 || f.maxGuests() > 50) throw new IllegalArgumentException("Guests must be between 1 and 50.");
        if (id == null) {
            id = jdbc.queryForObject("""
                    insert into guest_room (tenant_id, name, description, price_per_night, max_guests, instructions, active)
                    values (?, ?, ?, ?, ?, ?, ?) returning id""", UUID.class,
                    TenantContext.require().id(), f.name().strip(), blank(f.description()), f.pricePerNight(), f.maxGuests(),
                    blank(f.instructions()), f.active());
        } else if (jdbc.update("""
                update guest_room set name = ?, description = ?, price_per_night = ?, max_guests = ?, instructions = ?,
                       active = ?, updated_at = now() where id = ?""",
                f.name().strip(), blank(f.description()), f.pricePerNight(), f.maxGuests(), blank(f.instructions()),
                f.active(), id) == 0) {
            throw new IllegalArgumentException("That room no longer exists.");
        }
        return room(id);
    }

    /** Deletes a room that was never booked; a booked room can only be taken off the list (inactive). */
    @Transactional
    public void deleteRoom(UUID id) {
        Integer n = jdbc.queryForObject("select count(*) from guest_booking where room_id = ?", Integer.class, id);
        if (n != null && n > 0) {
            throw new IllegalStateException("This room has bookings, so it can't be deleted. Untick \"Open for booking\" instead.");
        }
        jdbc.update("delete from guest_room where id = ?", id);
    }

    public Settings settings() {
        return jdbc.query("select instructions, check_in_time, check_out_time from guesthouse_settings",
                rs -> rs.next() ? new Settings(rs.getString(1), rs.getTime(2).toLocalTime(), rs.getTime(3).toLocalTime())
                        : new Settings(null, LocalTime.of(15, 0), LocalTime.of(11, 0)));
    }

    public Settings saveSettings(Settings s) {
        jdbc.update("""
                insert into guesthouse_settings (tenant_id, instructions, check_in_time, check_out_time) values (?, ?, ?, ?)
                on conflict (tenant_id) do update set instructions = excluded.instructions,
                    check_in_time = excluded.check_in_time, check_out_time = excluded.check_out_time, updated_at = now()""",
                TenantContext.require().id(), blank(s.instructions()),
                Time.valueOf(s.checkInTime() == null ? LocalTime.of(15, 0) : s.checkInTime()),
                Time.valueOf(s.checkOutTime() == null ? LocalTime.of(11, 0) : s.checkOutTime()));
        return settings();
    }

    // ---- availability ---------------------------------------------------------------------------------------------

    public Availability availability(LocalDate from, LocalDate to) {
        if (to.isBefore(from) || ChronoUnit.DAYS.between(from, to) > 400) throw new IllegalArgumentException("Choose up to 400 days.");
        Map<UUID, List<LocalDate>> taken = new LinkedHashMap<>();
        for (Room r : rooms(false)) taken.put(r.id(), new ArrayList<>());
        jdbc.query("select room_id, check_in, check_out from guest_booking where status in " + HOLDING
                        + " and check_in <= ? and check_out > ?",
                rs -> {
                    var nights = taken.computeIfAbsent(rs.getObject(1, UUID.class), k -> new ArrayList<>());
                    LocalDate in = rs.getDate(2).toLocalDate(), out = rs.getDate(3).toLocalDate();
                    for (LocalDate d = in.isBefore(from) ? from : in; d.isBefore(out) && !d.isAfter(to); d = d.plusDays(1)) nights.add(d);
                },
                Date.valueOf(to), Date.valueOf(from));
        taken.values().forEach(l -> l.sort(null));
        return new Availability(from, to, taken);
    }

    // ---- the devotee ----------------------------------------------------------------------------------------------

    /** A devotee asks for a room; it is held for them until staff decide. */
    @Transactional
    public Booking request(String email, Request r) {
        Room room = checkStay(r.roomId(), r.checkIn(), r.checkOut(), r.guests());
        Contact c = contactFor(email);
        return create(room, c.getId(), email, c.getFullName(), blank(r.phone()), r.guests(), r.checkIn(), r.checkOut(),
                r.note(), null, null);
    }

    /**
     * A website visitor (no account) asks for a room; it is held for them until staff decide. They are matched to an
     * existing contact by email, phone or name, or a new contact is made.
     * @param baseUrl the website's address, for the link to their booking page in the email
     */
    @Transactional
    public Booking requestAsVisitor(VisitorRequest v, String baseUrl) {
        String name = required(v.name(), "Please give your full name.");
        String email = required(v.email(), "Please give your email address, so we can confirm your booking.");
        if (!EMAIL.matcher(email).matches() || email.length() > 254) throw new IllegalArgumentException("That email address doesn't look right.");
        String phone = required(v.phone(), "Please give a phone number.");
        if (!PHONE.matcher(phone).matches()) throw new IllegalArgumentException("That phone number doesn't look right.");
        if (name.length() > 200) throw new IllegalArgumentException("Please shorten your name.");
        if (v.note() != null && v.note().length() > 1000) throw new IllegalArgumentException("Please keep the note under 1,000 characters.");
        Room room = checkStay(v.roomId(), v.checkIn(), v.checkOut(), v.guests());
        String mail = email.toLowerCase(Locale.ROOT);
        UUID contactId = matcher.findOrCreate(ContactMatcher.DonorDetails.fromFullName(name, mail, phone), "Guest house booking")
                .map(m -> m.contact().getId()).orElseGet(() -> contactFor(mail).getId());
        entityManager.flush();                                        // the contact row must exist for the insert below
        return create(room, contactId, mail, name, phone, v.guests(), v.checkIn(), v.checkOut(), v.note(), newKey(), baseUrl);
    }

    /** Checks the dates and guests and locks the room. @return the room */
    private Room checkStay(UUID roomId, LocalDate checkIn, LocalDate checkOut, int guests) {
        LocalDate today = today();
        if (checkIn == null || checkOut == null) throw new IllegalArgumentException("Choose the check-in and check-out dates.");
        if (checkIn.isBefore(today)) throw new IllegalArgumentException("Check-in can't be in the past.");
        if (!checkOut.isAfter(checkIn)) throw new IllegalArgumentException("Check-out must be after check-in.");
        long nights = ChronoUnit.DAYS.between(checkIn, checkOut);
        if (nights > MAX_NIGHTS) throw new IllegalArgumentException("A stay can be up to " + MAX_NIGHTS + " nights.");
        if (checkIn.isAfter(today.plusDays(MAX_DAYS_AHEAD))) throw new IllegalArgumentException("Rooms can be booked up to a year ahead.");
        // lock the room, so two requests for the same nights can't both get in
        Room room = jdbc.query("select * from guest_room where id = ? and active for update",
                rs -> rs.next() ? room(rs) : null, roomId);
        if (room == null) throw new IllegalArgumentException("That room isn't open for booking.");
        if (guests < 1 || guests > room.maxGuests()) {
            throw new IllegalArgumentException(room.name() + " is for up to " + room.maxGuests() + (room.maxGuests() == 1 ? " guest." : " guests."));
        }
        Integer clash = jdbc.queryForObject("select count(*) from guest_booking where room_id = ? and status in " + HOLDING
                + " and check_in < ? and check_out > ?", Integer.class, room.id(), Date.valueOf(checkOut), Date.valueOf(checkIn));
        if (clash != null && clash > 0) throw new IllegalArgumentException("Sorry, " + room.name() + " is already taken on some of those nights.");
        return room;
    }

    private Booking create(Room room, UUID contactId, String email, String guestName, String phone, int guests,
                           LocalDate checkIn, LocalDate checkOut, String note, String key, String baseUrl) {
        long nights = ChronoUnit.DAYS.between(checkIn, checkOut);
        BigDecimal amount = room.pricePerNight().multiply(BigDecimal.valueOf(nights));
        UUID id = jdbc.queryForObject("""
                insert into guest_booking (tenant_id, room_id, contact_id, email, guest_name, phone, guests, check_in, check_out,
                                           amount, guest_note, access_key)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) returning id""", UUID.class,
                TenantContext.require().id(), room.id(), contactId, email, guestName, phone, guests,
                Date.valueOf(checkIn), Date.valueOf(checkOut), amount, blank(note), key);
        Booking b = booking(id);
        mailTo(email, firstName(b), "Guest house request received: " + stay(b),
                "Thank you for your request to stay at our guest house:\n\n" + summary(b)
                        + "\n\nWe'll email you once it is approved, with a link to pay and confirm your booking."
                        + (key == null ? "" : "\n\nYou can check your booking at any time here:\n" + visitorLink(baseUrl, id, key)));
        String notify = tenant().getNotificationEmail();
        if (notify != null && !notify.isBlank()) {
            mailer.send(notify.strip(), "New guest house request: " + b.guestName() + ", " + stay(b),
                    "A new guest house request is waiting for approval:\n\n" + summary(b) + "\nGuest: " + b.guestName()
                            + " (" + b.email() + (b.phone() == null ? "" : ", " + b.phone()) + ")"
                            + (b.guestNote() == null ? "" : "\nNote: " + b.guestNote())
                            + "\n\nApprove or reject it in SevaDesk: Admin > Guest house.");
        }
        return b;
    }

    public List<Booking> mine(String email) {
        return jdbc.query(select() + " where b.email = ? order by b.check_in desc limit 100", (rs, i) -> booking(rs), email);
    }

    /** Opens Stripe for an approved booking of this devotee. @return the Stripe page to send them to */
    @Transactional
    public String pay(String email, UUID id, String baseUrl) {
        Booking b = booking(id);
        if (!b.email().equalsIgnoreCase(email)) throw new IllegalArgumentException("That booking isn't yours.");
        if (b.status() == Status.CONFIRMED) throw new IllegalArgumentException("This booking is already paid.");
        if (b.status() != Status.APPROVED) throw new IllegalArgumentException("This booking is waiting for approval.");
        if (b.checkIn().isBefore(today())) throw new IllegalArgumentException("The check-in date has passed.");
        var started = checkout.start(new OrderCheckout.Payment(KIND, b.id().toString(),
                "Guest house: " + b.roomName() + ", " + stay(b),
                List.of(new OrderCheckout.Line(b.roomName() + ": " + b.nights() + (b.nights() == 1 ? " night" : " nights")
                        + " (" + stay(b) + ")", b.amount(), 1)),
                BigDecimal.ZERO, null, email, baseUrl + "/app/guesthouse?paid=1", baseUrl + "/app/guesthouse"));
        jdbc.update("update guest_booking set checkout_session = ?, updated_at = now() where id = ?", started.sessionId(), id);
        return started.url();
    }

    /** A booking for its website visitor, who has no account: the key from their link must match. */
    public Booking forVisitor(UUID id, String key) {
        String stored;
        try {
            stored = jdbc.queryForObject("select access_key from guest_booking where id = ?", String.class, id);
        } catch (org.springframework.dao.EmptyResultDataAccessException e) {
            stored = null;
        }
        if (stored == null || key == null || !MessageDigest.isEqual(stored.getBytes(StandardCharsets.UTF_8),
                key.getBytes(StandardCharsets.UTF_8))) {
            throw new IllegalArgumentException("That link isn't valid. Please use the link in your email.");
        }
        return booking(id);
    }

    /** The key in a website visitor's links (for the website's redirect after they ask); null for app bookings. */
    public String accessKey(UUID id) {
        return jdbc.queryForObject("select access_key from guest_booking where id = ?", String.class, id);
    }

    public boolean paymentsEnabled() {
        return checkout.enabled();
    }

    /** Opens Stripe for an approved booking of a website visitor. @return the Stripe page to send them to */
    @Transactional
    public String payAsVisitor(UUID id, String key, String baseUrl) {
        Booking b = forVisitor(id, key);
        if (b.status() == Status.CONFIRMED) throw new IllegalArgumentException("This booking is already paid.");
        if (b.status() != Status.APPROVED) throw new IllegalArgumentException("This booking is waiting for approval.");
        if (b.checkIn().isBefore(today())) throw new IllegalArgumentException("The check-in date has passed.");
        String link = visitorLink(baseUrl, id, key);
        var started = checkout.start(new OrderCheckout.Payment(KIND, b.id().toString(),
                "Guest house: " + b.roomName() + ", " + stay(b),
                List.of(new OrderCheckout.Line(b.roomName() + ": " + b.nights() + (b.nights() == 1 ? " night" : " nights")
                        + " (" + stay(b) + ")", b.amount(), 1)),
                BigDecimal.ZERO, null, b.email(), link + "&paid=1", link));
        jdbc.update("update guest_booking set checkout_session = ?, updated_at = now() where id = ?", started.sessionId(), id);
        return started.url();
    }

    /** Where the guest pays: their website booking page if they asked there, otherwise the app. */
    private String payLink(UUID id, String baseUrl) {
        String key = accessKey(id);
        return key == null ? baseUrl + "/app/guesthouse" : visitorLink(baseUrl, id, key);
    }

    private static String visitorLink(String baseUrl, UUID id, String key) {
        return (baseUrl == null ? "" : baseUrl) + "/guest-house/booking/" + id + "?key=" + key;
    }

    private static String newKey() {
        byte[] b = new byte[24];
        RANDOM.nextBytes(b);
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static String required(String v, String message) {
        if (v == null || v.isBlank()) throw new IllegalArgumentException(message);
        return v.strip();
    }

    /** Stripe's webhook: the booking is paid, so it is confirmed. Repeat deliveries do nothing. */
    @EventListener
    @Transactional
    public void onPaid(CheckoutPaid paid) {
        if (!KIND.equals(paid.kind())) return;
        UUID id;
        try {
            id = UUID.fromString(paid.reference());
        } catch (IllegalArgumentException e) {
            log.warn("Stripe payment for an unknown guest house booking '{}'", paid.reference());
            return;
        }
        int n = jdbc.update("""
                update guest_booking set status = 'CONFIRMED', paid_at = ?, payment_intent = ?, checkout_session = ?,
                       updated_at = now()
                where id = ? and status in ('APPROVED', 'REQUESTED')""",
                Timestamp.from(paid.paidAt()), paid.paymentReference(), paid.sessionId(), id);
        if (n == 0) {
            log.info("Stripe payment for guest house booking {} that is not awaiting payment (repeat delivery?)", id);
            return;
        }
        Booking b = booking(id);
        mailTo(b.email(), firstName(b), "Booking confirmed: " + stay(b),
                "Thank you, your payment of " + money(b.amount()) + " was received and your stay is confirmed:\n\n"
                        + summary(b) + "\n\n" + instructions(b));
    }

    // ---- staff ----------------------------------------------------------------------------------------------------

    /** status null: all; otherwise those in that state. Newest stays first, requests waiting for approval on top. */
    public List<Booking> bookings(Status status, LocalDate from, LocalDate to) {
        return jdbc.query(select() + " where (?::varchar is null or b.status = ?) and b.check_out >= ? and b.check_in <= ?"
                        + " order by (b.status = 'REQUESTED') desc, b.check_in, b.created_at",
                (rs, i) -> booking(rs), status == null ? null : status.name(), status == null ? null : status.name(),
                Date.valueOf(from), Date.valueOf(to));
    }

    @Transactional
    public Booking approve(UUID id, String note, String by, String baseUrl) {
        Booking b = decide(id, Status.REQUESTED, Status.APPROVED, note, by);
        mailTo(b.email(), firstName(b), "Approved: please pay to confirm your stay, " + stay(b),
                "Good news: your guest house request is approved.\n\n" + summary(b)
                        + (blank(note) == null ? "" : "\n\nNote from the temple: " + note.strip())
                        + "\n\nPlease pay " + money(b.amount()) + " to confirm your booking:\n" + payLink(b.id(), baseUrl)
                        + "\n\nThe room is held for you until you pay.");
        return b;
    }

    @Transactional
    public Booking reject(UUID id, String reason, String by) {
        Booking b = decide(id, Status.REQUESTED, Status.REJECTED, reason, by);
        mailTo(b.email(), firstName(b), "Guest house request: " + stay(b),
                "We're sorry, we can't offer the room for these dates:\n\n" + summary(b)
                        + (blank(reason) == null ? "" : "\n\nReason: " + reason.strip())
                        + "\n\nPlease contact the temple if you have questions, or request other dates.");
        return b;
    }

    /**
     * Cancels a booking that is requested, approved or confirmed; if it was paid, refund (0 to the amount paid) goes
     * back on Stripe first, and the booking is only cancelled if Stripe makes the refund.
     */
    @Transactional
    public Booking cancel(UUID id, String reason, BigDecimal refund, String by) {
        Booking b = booking(id);
        if (b.status() == Status.REJECTED || b.status() == Status.CANCELLED) throw new IllegalArgumentException("This booking is already closed.");
        BigDecimal back = refund == null ? BigDecimal.ZERO : refund;
        if (back.signum() > 0) {
            if (b.status() != Status.CONFIRMED) throw new IllegalArgumentException("Nothing was paid for this booking, so there is nothing to refund.");
            if (back.compareTo(b.amount()) > 0) throw new IllegalArgumentException("The refund can't be more than the " + money(b.amount()) + " paid.");
            String intent = jdbc.queryForObject("select payment_intent from guest_booking where id = ?", String.class, id);
            if (intent == null) throw new IllegalStateException("The Stripe payment for this booking wasn't recorded; refund it in Stripe.");
            checkout.refund(intent, back);
        }
        jdbc.update("""
                update guest_booking set status = 'CANCELLED', staff_note = ?, refunded = ?, decided_by = ?, updated_at = now()
                where id = ?""", blank(reason), back, by, id);
        Booking done = booking(id);
        mailTo(done.email(), firstName(done), "Booking cancelled: " + stay(done),
                "Your guest house booking has been cancelled:\n\n" + summary(done)
                        + (blank(reason) == null ? "" : "\n\nReason: " + reason.strip())
                        + (back.signum() > 0 ? "\n\nA refund of " + money(back) + " is on its way to your card; it may take 5 to 10 days to appear."
                        : "") + "\n\nPlease contact the temple if you have questions.");
        return done;
    }

    /** The 6 AM reminder: confirmed guests arriving tomorrow get the check-in instructions. @return how many */
    @Transactional
    public int sendReminders(LocalDate today) {
        int sent = 0;
        for (Booking b : jdbc.query(select() + " where b.status = 'CONFIRMED' and b.check_in = ? and b.reminder_sent_at is null",
                (rs, i) -> booking(rs), Date.valueOf(today.plusDays(1)))) {
            if (mailTo(b.email(), firstName(b), "See you tomorrow: your guest house stay, " + stay(b),
                    "We look forward to welcoming you tomorrow.\n\n" + summary(b) + "\n\n" + instructions(b))) {
                jdbc.update("update guest_booking set reminder_sent_at = now() where id = ?", b.id());
                sent++;
            }
        }
        return sent;
    }

    // ---- helpers --------------------------------------------------------------------------------------------------

    private Booking decide(UUID id, Status from, Status to, String note, String by) {
        int n = jdbc.update("update guest_booking set status = ?, staff_note = ?, decided_by = ?, updated_at = now() where id = ? and status = ?",
                to.name(), blank(note), by, id, from.name());
        if (n == 0) throw new IllegalArgumentException("This booking is no longer waiting for approval.");
        return booking(id);
    }

    private Contact contactFor(String email) {
        return contacts.findFirstByEmailIgnoreCaseOrderByCreatedAtAsc(email).orElseGet(() -> {
            String display = users.findByEmailIgnoreCase(email).map(u -> u.getDisplayName()).orElse(null);
            String[] parts = display == null || display.isBlank() ? new String[]{email} : display.strip().split("\\s+", 2);
            var c = new Contact(parts[0], parts.length > 1 ? parts[1] : null);
            c.setEmail(email);
            c.setCustomFields(new HashMap<>(Map.of("source", "app")));
            return contacts.saveAndFlush(c);
        });
    }

    private String instructions(Booking b) {
        Settings s = settings();
        var time = DateTimeFormatter.ofPattern("h:mm a", Locale.US);
        String room = jdbc.queryForObject("select instructions from guest_room where id = ?", String.class, b.roomId());
        StringBuilder out = new StringBuilder("Check-in: from " + time.format(s.checkInTime()) + " on " + day(b.checkIn())
                + "\nCheck-out: by " + time.format(s.checkOutTime()) + " on " + day(b.checkOut()));
        if (blank(s.instructions()) != null) out.append("\n\n").append(s.instructions().strip());
        if (blank(room) != null) out.append("\n\n").append(b.roomName()).append(":\n").append(room.strip());
        return out.toString();
    }

    private String summary(Booking b) {
        return "Room: " + b.roomName() + "\nDates: " + day(b.checkIn()) + " to " + day(b.checkOut()) + " (" + b.nights()
                + (b.nights() == 1 ? " night" : " nights") + ")\nGuests: " + b.guests() + "\nTotal: " + money(b.amount());
    }

    private boolean mailTo(String email, String firstName, String subject, String body) {
        String temple = tenant().getName();
        return mailer.send(email, subject + " (" + temple + ")",
                "Hare Krishna " + (firstName == null || firstName.isBlank() ? "" : firstName) + ",\n\n" + body
                        + "\n\nHare Krishna,\n" + temple + "\n");
    }

    private String firstName(Booking b) {
        return contacts.findById(b.contactId()).map(Contact::getFirstName).orElse("");
    }

    private Tenant tenant() {
        return tenants.findById(TenantContext.require().id()).orElseThrow();
    }

    private String money(BigDecimal amount) {
        var f = NumberFormat.getCurrencyInstance(Locale.US);
        f.setCurrency(Currency.getInstance(TenantContext.require().currency()));
        return f.format(amount);
    }

    private static String stay(Booking b) {
        var f = DateTimeFormatter.ofPattern("MMM d", Locale.US);
        return f.format(b.checkIn()) + " to " + f.format(b.checkOut());
    }

    private static String day(LocalDate d) {
        return d.format(DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", Locale.US));
    }

    private LocalDate today() {
        return LocalDate.now(TenantContext.require().zone());
    }

    private Room room(UUID id) {
        return jdbc.query("select * from guest_room where id = ?", rs -> rs.next() ? room(rs) : null, id);
    }

    private static Room room(ResultSet rs) throws SQLException {
        return new Room(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("description"),
                rs.getBigDecimal("price_per_night"), rs.getInt("max_guests"), rs.getString("instructions"), rs.getBoolean("active"));
    }

    private static String select() {
        return "select b.*, r.name as room_name from guest_booking b join guest_room r on r.id = b.room_id";
    }

    Booking booking(UUID id) {
        var list = jdbc.query(select() + " where b.id = ?", (rs, i) -> booking(rs), id);
        if (list.isEmpty()) throw new IllegalArgumentException("That booking doesn't exist.");
        return list.get(0);
    }

    private static Booking booking(ResultSet rs) throws SQLException {
        LocalDate in = rs.getDate("check_in").toLocalDate(), out = rs.getDate("check_out").toLocalDate();
        Timestamp paid = rs.getTimestamp("paid_at");
        return new Booking(rs.getObject("id", UUID.class), rs.getObject("room_id", UUID.class), rs.getString("room_name"),
                rs.getObject("contact_id", UUID.class), rs.getString("email"), rs.getString("guest_name"), rs.getString("phone"),
                rs.getInt("guests"), in, out, (int) ChronoUnit.DAYS.between(in, out), rs.getBigDecimal("amount"),
                Status.valueOf(rs.getString("status")), rs.getString("guest_note"), rs.getString("staff_note"),
                paid == null ? null : paid.toInstant(), rs.getBigDecimal("refunded"), rs.getTimestamp("created_at").toInstant());
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
