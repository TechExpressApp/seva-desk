package com.sevadesk.volunteers;

import com.sevadesk.contacts.Contact;
import com.sevadesk.contacts.ContactRepository;
import com.sevadesk.contacts.DevoteeStatus;
import com.sevadesk.platform.AppUserRepository;
import com.sevadesk.platform.Mailer;
import com.sevadesk.platform.TenantContext;
import com.sevadesk.platform.TenantRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Time;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Volunteer services: a service slot is one service on one date (e.g. Mangala Arati, 28 Dec, 4:30-5:15 AM) that needs
 * a number of devotees. Coordinators create slots (optionally repeating daily or weekly) and assign devotees who are
 * qualified; devotees sign themselves up for services open to Anyone in the app. Devotees are emailed when assigned, removed,
 * or when a service of theirs is cancelled.
 */
@Service
public class VolunteerServices {

    public enum Repeat { NONE, DAILY, WEEKLY }

    public record Assignee(UUID contactId, String name, String email, boolean selfSignup) {}

    public record ServiceView(UUID id, String name, Qualification qualification, String qualificationLabel,
                              LocalDate date, LocalTime startTime, LocalTime endTime, int needed, String notes,
                              UUID seriesId, List<Assignee> assigned) {}

    public record NewService(String name, Qualification qualification, LocalDate date, LocalTime startTime,
                             LocalTime endTime, int needed, String notes, Repeat repeat, Set<DayOfWeek> days,
                             LocalDate until) {}

    public record Devotee(UUID contactId, String name, String email, String phone, DevoteeStatus status,
                          boolean coreDevotee) {}

    /** A service of the signed-in devotee; canWithdraw: an Anyone service that hasn't started yet. */
    public record MyService(UUID id, String name, String qualificationLabel, LocalDate date, LocalTime startTime,
                            LocalTime endTime, String notes, boolean canWithdraw) {}

    /** An Anyone service with room left, for devotees to join. */
    public record OpenService(UUID id, String name, LocalDate date, LocalTime startTime, LocalTime endTime,
                              String notes, int needed, int taken, boolean joined) {}

    public record Mine(List<MyService> upcoming, List<OpenService> open) {}

    static final int MAX_SLOTS = 400;

    private final JdbcTemplate jdbc;
    private final ContactRepository contacts;
    private final AppUserRepository users;
    private final TenantRepository tenants;
    private final Mailer mailer;

    VolunteerServices(JdbcTemplate jdbc, ContactRepository contacts, AppUserRepository users, TenantRepository tenants,
                      Mailer mailer) {
        this.jdbc = jdbc;
        this.contacts = contacts;
        this.users = users;
        this.tenants = tenants;
        this.mailer = mailer;
    }

    // ---- services -------------------------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public List<ServiceView> list(LocalDate from, LocalDate to) {
        List<ServiceView> services = jdbc.query("""
                select * from volunteer_service where service_date between ? and ?
                order by service_date, starts_at, name""", (rs, i) -> view(rs, new ArrayList<>()), Date.valueOf(from), Date.valueOf(to));
        if (services.isEmpty()) return services;
        Map<UUID, List<Assignee>> byService = new HashMap<>();
        services.forEach(s -> byService.put(s.id(), s.assigned()));
        jdbc.query("""
                select a.service_id, a.self_signup, c.id, c.first_name, c.last_name, c.email
                from volunteer_assignment a join contact c on c.id = a.contact_id
                join volunteer_service s on s.id = a.service_id
                where s.service_date between ? and ?
                order by a.created_at""",
                rs -> {
                    var list = byService.get(rs.getObject("service_id", UUID.class));
                    if (list != null) list.add(new Assignee(rs.getObject("id", UUID.class),
                            name(rs.getString("first_name"), rs.getString("last_name")), rs.getString("email"),
                            rs.getBoolean("self_signup")));
                },
                Date.valueOf(from), Date.valueOf(to));
        return services;
    }

    /** Creates the slot, or one slot per date when it repeats. @return how many were created */
    @Transactional
    public int create(NewService s) {
        checkTimes(s.startTime(), s.endTime());
        List<LocalDate> dates = dates(s);
        UUID series = dates.size() > 1 ? UUID.randomUUID() : null;
        UUID tenant = TenantContext.require().id();
        for (LocalDate d : dates) {
            jdbc.update("""
                    insert into volunteer_service (tenant_id, name, qualification, service_date, starts_at, ends_at,
                                                   needed, notes, series_id)
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                    tenant, s.name().strip(), s.qualification().name(), Date.valueOf(d), Time.valueOf(s.startTime()),
                    Time.valueOf(s.endTime()), s.needed(), blank(s.notes()), series);
        }
        return dates.size();
    }

    /** Changes one slot. Refused if devotees on it would no longer qualify, or more are on it than it would need. */
    @Transactional
    public ServiceView update(UUID id, NewService s) {
        checkTimes(s.startTime(), s.endTime());
        ServiceView old = find(id);
        List<String> unqualified = new ArrayList<>();
        for (Assignee a : old.assigned()) {
            Contact c = contacts.findById(a.contactId()).orElse(null);
            if (c != null && !s.qualification().allows(c.getDevoteeStatus(), c.isCoreDevotee())) unqualified.add(a.name());
        }
        if (!unqualified.isEmpty()) {
            throw new IllegalArgumentException("Not qualified for a " + s.qualification().label() + ": "
                    + String.join(", ", unqualified) + ". Remove them from the service first.");
        }
        if (old.assigned().size() > s.needed()) {
            throw new IllegalArgumentException(old.assigned().size() + " devotees are on this service. "
                    + "Remove some before lowering the number needed.");
        }
        jdbc.update("""
                update volunteer_service set name = ?, qualification = ?, service_date = ?, starts_at = ?, ends_at = ?,
                       needed = ?, notes = ?, updated_at = now() where id = ?""",
                s.name().strip(), s.qualification().name(), Date.valueOf(s.date()), Time.valueOf(s.startTime()),
                Time.valueOf(s.endTime()), s.needed(), blank(s.notes()), id);
        return find(id);
    }

    /**
     * Deletes the slot, or with following, this slot and the later ones of its series. Devotees on them get one
     * email listing what was cancelled. @return how many slots were deleted
     */
    @Transactional
    public int delete(UUID id, boolean following, String by) {
        ServiceView s = find(id);
        List<ServiceView> gone = following && s.seriesId() != null
                ? list(s.date(), LocalDate.of(9999, 12, 31)).stream().filter(v -> s.seriesId().equals(v.seriesId())).toList()
                : List.of(s);
        Map<UUID, List<ServiceView>> byDevotee = new LinkedHashMap<>();
        for (ServiceView v : gone) {
            for (Assignee a : v.assigned()) byDevotee.computeIfAbsent(a.contactId(), k -> new ArrayList<>()).add(v);
        }
        for (ServiceView v : gone) jdbc.update("delete from volunteer_service where id = ?", v.id());
        byDevotee.forEach((contactId, services) -> contacts.findById(contactId).ifPresent(c -> {
            if (!services.get(0).date().isBefore(today())) {
                mail(c, (services.size() == 1 ? "A service was cancelled: " : services.size() + " services were cancelled: ")
                                + services.get(0).name(),
                        "The following " + (services.size() == 1 ? "service has" : "services have") + " been cancelled:\n\n"
                                + String.join("\n", services.stream().map(VolunteerServices::when).toList())
                                + "\n\nYou don't need to come for " + (services.size() == 1 ? "it" : "them") + ".");
            }
        }));
        return gone.size();
    }

    // ---- devotees -------------------------------------------------------------------------------------------------

    /**
     * Devotees to assign. filter: a qualification (SECOND_INITIATION, FIRST_INITIATION, CORE_DEVOTEE, ANYONE) or ALL; q narrows by name, email or phone. Core devotees first, then by name; at most 100.
     */
    @Transactional(readOnly = true)
    public List<Devotee> devotees(String filter, String q) {
        String where = java.util.Arrays.stream(Qualification.values()).filter(x -> x.name().equals(filter))
                .findFirst().map(Qualification::where).orElse("true");
        String like = "%" + (q == null ? "" : q.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT)) + "%";
        return jdbc.query("""
                select c.id, c.first_name, c.last_name, c.email, c.phone, c.devotee_status, c.core_devotee
                from contact c
                where %s and (lower(trim(c.first_name || ' ' || coalesce(c.last_name, ''))) like ?
                       or lower(coalesce(c.email, '')) like ? or coalesce(c.phone, '') like ?
                       or lower(coalesce(c.initiated_name, '')) like ?)
                order by c.core_devotee desc, lower(c.first_name), lower(coalesce(c.last_name, ''))
                limit 100""".formatted(where),
                (rs, i) -> new Devotee(rs.getObject("id", UUID.class), name(rs.getString("first_name"), rs.getString("last_name")),
                        rs.getString("email"), rs.getString("phone"),
                        rs.getString("devotee_status") == null ? null : DevoteeStatus.valueOf(rs.getString("devotee_status")),
                        rs.getBoolean("core_devotee")),
                like, like, like, like);
    }

    // ---- assignments ----------------------------------------------------------------------------------------------

    /** Puts a devotee on a service: they must qualify, there must be room, and they can't be elsewhere then. */
    @Transactional
    public ServiceView assign(UUID serviceId, UUID contactId, String by, boolean self) {
        ServiceView s = find(serviceId);
        Contact c = contacts.findById(contactId).orElseThrow(() -> new IllegalArgumentException("Unknown devotee"));
        if (s.assigned().stream().anyMatch(a -> a.contactId().equals(contactId))) {
            throw new IllegalArgumentException(c.getFullName() + " is already on this service.");
        }
        if (!s.qualification().allows(c.getDevoteeStatus(), c.isCoreDevotee())) {
            throw new IllegalArgumentException(c.getFullName() + " can't do a " + s.qualification().label() + ": it is for "
                    + s.qualification().who().toLowerCase(Locale.ROOT) + ". Set their status on the Contacts page if it has changed.");
        }
        if (s.assigned().size() >= s.needed()) {
            throw new IllegalArgumentException(self ? "Sorry, this service is already full."
                    : "This service already has the " + s.needed() + (s.needed() == 1 ? " devotee" : " devotees") + " it needs.");
        }
        List<String> clash = jdbc.queryForList("""
                select s.name from volunteer_assignment a join volunteer_service s on s.id = a.service_id
                where a.contact_id = ? and s.service_date = ? and s.starts_at < ? and s.ends_at > ?""",
                String.class, contactId, Date.valueOf(s.date()), Time.valueOf(s.endTime()), Time.valueOf(s.startTime()));
        if (!clash.isEmpty()) {
            throw new IllegalArgumentException((self ? "You are" : c.getFullName() + " is") + " already doing "
                    + clash.get(0) + " at that time.");
        }
        jdbc.update("""
                insert into volunteer_assignment (tenant_id, service_id, contact_id, self_signup, assigned_by)
                values (?, ?, ?, ?, ?)""", TenantContext.require().id(), serviceId, contactId, self, by);
        mail(c, (self ? "You signed up: " : "Your service: ") + s.name() + ", " + day(s.date()),
                (self ? "Thank you for signing up for this service:" : "You have been given this service:")
                        + "\n\n" + when(s) + (s.notes() == null ? "" : "\n" + s.notes())
                        + "\n\nYou can see all your services in the app under My services.");
        return find(serviceId);
    }

    @Transactional
    public ServiceView unassign(UUID serviceId, UUID contactId, boolean self) {
        ServiceView s = find(serviceId);
        int n = jdbc.update("delete from volunteer_assignment where service_id = ? and contact_id = ?", serviceId, contactId);
        if (n == 0) throw new IllegalArgumentException("That devotee isn't on this service.");
        if (!self && !s.date().isBefore(today())) {
            contacts.findById(contactId).ifPresent(c -> mail(c, "Service changed: " + s.name() + ", " + day(s.date()),
                    "You are no longer scheduled for this service:\n\n" + when(s)
                            + "\n\nIf you have questions, please contact the temple."));
        }
        return find(serviceId);
    }

    // ---- the signed-in devotee ------------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public Mine mine(String email) {
        List<UUID> mineIds = contacts.findAllByEmailIgnoreCase(email).stream().map(Contact::getId).toList();
        LocalDate today = today();
        List<MyService> upcoming = new ArrayList<>();
        if (!mineIds.isEmpty()) {
            jdbc.query("""
                    select s.*, a.self_signup from volunteer_assignment a join volunteer_service s on s.id = a.service_id
                    where a.contact_id = any (?) and s.service_date >= ?
                    order by s.service_date, s.starts_at limit 200""",
                    rs -> {
                        var v = view(rs, List.of());
                        upcoming.add(new MyService(v.id(), v.name(), v.qualificationLabel(), v.date(), v.startTime(),
                                v.endTime(), v.notes(), v.qualification() == Qualification.ANYONE && notStarted(v)));
                    },
                    jdbc.execute((java.sql.Connection con) -> con.createArrayOf("uuid", mineIds.toArray())), Date.valueOf(today));
        }
        return new Mine(upcoming, open(mineIds));
    }

    /** Anyone services in the next 60 days that haven't started and still have room, for the public website. */
    @Transactional(readOnly = true)
    public List<OpenService> openToAnyone() {
        return open(List.of());
    }

    /** Anyone services in the next 60 days that haven't started, with room left or already joined by one of mineIds. */
    private List<OpenService> open(List<UUID> mineIds) {
        LocalDate today = today();
        List<OpenService> open = new ArrayList<>();
        jdbc.query("""
                select s.*, (select count(*) from volunteer_assignment a where a.service_id = s.id) as taken,
                       exists (select 1 from volunteer_assignment a where a.service_id = s.id and a.contact_id = any (?)) as joined
                from volunteer_service s
                where s.qualification = 'ANYONE' and s.service_date between ? and ?
                order by s.service_date, s.starts_at limit 300""",
                rs -> {
                    var v = view(rs, List.of());
                    int taken = rs.getInt("taken");
                    boolean joined = rs.getBoolean("joined");
                    if (notStarted(v) && (joined || taken < v.needed())) {
                        open.add(new OpenService(v.id(), v.name(), v.date(), v.startTime(), v.endTime(), v.notes(),
                                v.needed(), taken, joined));
                    }
                },
                jdbc.execute((java.sql.Connection con) -> con.createArrayOf("uuid", mineIds.toArray())),
                Date.valueOf(today), Date.valueOf(today.plusDays(60)));
        return open;
    }

    /** The devotee signs up for an Anyone service; a contact is made for them if the temple has none yet. */
    @Transactional
    public void signUp(String email, UUID serviceId) {
        ServiceView s = find(serviceId);
        if (s.qualification() != Qualification.ANYONE) {
            throw new IllegalArgumentException("Only services open to anyone can be joined in the app.");
        }
        if (!notStarted(s)) throw new IllegalArgumentException("This service has already started.");
        Contact c = contacts.findFirstByEmailIgnoreCaseOrderByCreatedAtAsc(email).orElseGet(() -> {
            String display = users.findByEmailIgnoreCase(email).map(u -> u.getDisplayName()).orElse(null);
            String[] parts = display == null || display.isBlank() ? new String[]{email} : display.strip().split("\\s+", 2);
            var created = new Contact(parts[0], parts.length > 1 ? parts[1] : null);
            created.setEmail(email);
            created.setCustomFields(new HashMap<>(Map.of("source", "app")));
            return contacts.saveAndFlush(created);
        });
        assign(serviceId, c.getId(), email, true);
    }

    /** The devotee withdraws from an Anyone service that hasn't started. */
    @Transactional
    public void withdraw(String email, UUID serviceId) {
        ServiceView s = find(serviceId);
        if (s.qualification() != Qualification.ANYONE) {
            throw new IllegalArgumentException("Please contact the temple to change a " + s.qualification().label() + ".");
        }
        if (!notStarted(s)) throw new IllegalArgumentException("This service has already started.");
        var mine = contacts.findAllByEmailIgnoreCase(email).stream().map(Contact::getId).toList();
        var on = s.assigned().stream().filter(a -> mine.contains(a.contactId())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("You aren't signed up for this service."));
        unassign(serviceId, on.contactId(), true);
    }

    // ---- helpers --------------------------------------------------------------------------------------------------

    private ServiceView find(UUID id) {
        LocalDate date = jdbc.query("select service_date from volunteer_service where id = ?",
                rs -> rs.next() ? rs.getDate(1).toLocalDate() : null, id);
        if (date == null) throw new IllegalArgumentException("That service no longer exists.");
        return list(date, date).stream().filter(s -> s.id().equals(id)).findFirst().orElseThrow();
    }

    private static ServiceView view(ResultSet rs, List<Assignee> assigned) throws SQLException {
        var q = Qualification.valueOf(rs.getString("qualification"));
        return new ServiceView(rs.getObject("id", UUID.class), rs.getString("name"), q, q.label(),
                rs.getDate("service_date").toLocalDate(), rs.getTime("starts_at").toLocalTime(),
                rs.getTime("ends_at").toLocalTime(), rs.getInt("needed"), rs.getString("notes"),
                rs.getObject("series_id", UUID.class), assigned);
    }

    private static List<LocalDate> dates(NewService s) {
        Repeat repeat = s.repeat() == null ? Repeat.NONE : s.repeat();
        if (repeat == Repeat.NONE) return List.of(s.date());
        if (s.until() == null || s.until().isBefore(s.date())) {
            throw new IllegalArgumentException("Choose the date the service repeats until (on or after the first date).");
        }
        if (s.until().isAfter(s.date().plusYears(1))) throw new IllegalArgumentException("A service can repeat for up to a year.");
        Set<DayOfWeek> days = s.days() == null || s.days().isEmpty() ? Set.of(s.date().getDayOfWeek()) : s.days();
        List<LocalDate> dates = new ArrayList<>();
        for (LocalDate d = s.date(); !d.isAfter(s.until()); d = d.plusDays(1)) {
            if (repeat == Repeat.DAILY || days.contains(d.getDayOfWeek())) dates.add(d);
        }
        if (dates.isEmpty()) throw new IllegalArgumentException("None of the chosen days fall in those dates.");
        if (dates.size() > MAX_SLOTS) throw new IllegalArgumentException("That would make more than " + MAX_SLOTS + " services.");
        return dates;
    }

    private static void checkTimes(LocalTime start, LocalTime end) {
        if (!end.isAfter(start)) throw new IllegalArgumentException("The end time must be after the start time.");
    }

    private boolean notStarted(ServiceView s) {
        return LocalDateTime.of(s.date(), s.startTime()).isAfter(LocalDateTime.now(TenantContext.require().zone()));
    }

    private LocalDate today() {
        return LocalDate.now(TenantContext.require().zone());
    }

    private void mail(Contact c, String subject, String body) {
        if (c.getEmail() == null || c.getEmail().isBlank()) return;
        String temple = tenants.findById(TenantContext.require().id()).map(t -> t.getName()).orElse("the temple");
        mailer.send(c.getEmail().strip(), subject + " (" + temple + ")",
                "Hare Krishna " + c.getFirstName() + ",\n\n" + body + "\n\nThank you for your seva!\n" + temple + "\n");
    }

    private static String when(ServiceView s) {
        var time = DateTimeFormatter.ofPattern("h:mm a", Locale.US);
        return s.name() + " (" + s.qualificationLabel() + "): " + day(s.date()) + ", "
                + time.format(s.startTime()) + " to " + time.format(s.endTime());
    }

    private static String day(LocalDate d) {
        return d.format(DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", Locale.US));
    }

    private static String name(String first, String last) {
        return (first + (last == null || last.isBlank() ? "" : " " + last)).strip();
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
