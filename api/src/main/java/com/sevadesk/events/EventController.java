package com.sevadesk.events;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.UUID;

/** Admin API for events. Saving a PUBLISHED event makes it visible on the public website immediately. */
@RestController
@RequestMapping("/api/events")
@PreAuthorize("hasAnyRole('ADMIN','EVENT_COORDINATOR')")
class EventController {

    record EventForm(@NotBlank @Size(max = 200) String title, @Size(max = 400) String summary, String description,
                     @NotNull Instant startsAt, Instant endsAt, @Size(max = 200) String location,
                     @Size(max = 500) String imageUrl, @Size(max = 500) String registrationUrl,
                     @NotNull Event.Status status, Boolean showRegister, Boolean showDonate) {}

    record EventView(UUID id, String slug, String title, String summary, String description, Instant startsAt,
                     Instant endsAt, String location, String imageUrl, String registrationUrl, Event.Status status,
                     String publicUrl, String flyerUrl, boolean showRegister, boolean showDonate) {
        static EventView of(Event e) {
            return new EventView(e.getId(), e.getSlug(), e.getTitle(), e.getSummary(), e.getDescription(),
                    e.getStartsAt(), e.getEndsAt(), e.getLocation(), e.getImageUrl(), e.getRegistrationUrl(),
                    e.getStatus(), "/events/" + e.getSlug(), e.getFlyerUrl(), e.isShowRegister(), e.isShowDonate());
        }
    }

    static final int MAX_FLYER_BYTES = 4 * 1024 * 1024;

    private final EventRepository events;
    private final EventService service;
    private final EventFlyerRepository flyers;

    EventController(EventRepository events, EventService service, EventFlyerRepository flyers) {
        this.events = events;
        this.service = service;
        this.flyers = flyers;
    }

    /** Uploads (or replaces) the event's flyer: a JPEG, PNG or WebP image up to 4 MB. */
    @PostMapping(path = "/{id}/flyer", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    @Transactional
    EventView uploadFlyer(@PathVariable UUID id,
                          @org.springframework.web.bind.annotation.RequestPart("file")
                          org.springframework.web.multipart.MultipartFile file) throws java.io.IOException {
        var e = find(id);
        if (file.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a flyer to upload.");
        if (file.getSize() > MAX_FLYER_BYTES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "That flyer is too large. Please use an image under 4 MB.");
        }
        byte[] data = file.getBytes();
        String type = imageType(data);
        if (type == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Please upload the flyer as a JPEG, PNG or WebP image (for a PDF, save or export it as an image first).");
        }
        var flyer = flyers.findById(id).orElseGet(() -> new EventFlyer(id));
        flyer.replace(type, data);
        flyers.save(flyer);
        e.flyerChanged();
        return EventView.of(e);
    }

    @DeleteMapping("/{id}/flyer")
    @Transactional
    EventView deleteFlyer(@PathVariable UUID id) {
        var e = find(id);
        flyers.findById(id).ifPresent(flyers::delete);
        e.flyerRemoved();
        return EventView.of(e);
    }

    /** The image's real type from its first bytes (never trusts the file name). */
    static String imageType(byte[] d) {
        if (d.length > 3 && (d[0] & 0xFF) == 0xFF && (d[1] & 0xFF) == 0xD8 && (d[2] & 0xFF) == 0xFF) return "image/jpeg";
        if (d.length > 8 && (d[0] & 0xFF) == 0x89 && d[1] == 'P' && d[2] == 'N' && d[3] == 'G') return "image/png";
        if (d.length > 12 && d[0] == 'R' && d[1] == 'I' && d[2] == 'F' && d[3] == 'F'
                && d[8] == 'W' && d[9] == 'E' && d[10] == 'B' && d[11] == 'P') return "image/webp";
        return null;
    }

    @GetMapping
    Page<EventView> list(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size) {
        return events.findAllByOrderByStartsAtDesc(PageRequest.of(page, Math.min(size, 100))).map(EventView::of);
    }

    @GetMapping("/{id}")
    EventView get(@PathVariable UUID id) {
        return EventView.of(find(id));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    EventView create(@Valid @RequestBody EventForm f) {
        validate(f);
        var e = new Event(service.uniqueSlug(f.title(), f.startsAt()));
        apply(e, f);
        return EventView.of(events.save(e));
    }

    @PutMapping("/{id}")
    @Transactional
    EventView update(@PathVariable UUID id, @Valid @RequestBody EventForm f) {
        validate(f);
        var e = find(id);
        apply(e, f);
        return EventView.of(e);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void delete(@PathVariable UUID id) {
        events.delete(find(id));
    }

    private Event find(UUID id) {
        return events.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Event not found"));
    }

    private static void validate(EventForm f) {
        if (f.endsAt() != null && f.endsAt().isBefore(f.startsAt())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The end time must be after the start time");
        }
    }

    private static void apply(Event e, EventForm f) {
        e.setTitle(f.title().trim());
        e.setSummary(f.summary());
        e.setDescription(f.description());
        e.setStartsAt(f.startsAt());
        e.setEndsAt(f.endsAt());
        e.setLocation(f.location());
        e.setImageUrl(f.imageUrl());
        e.setRegistrationUrl(f.registrationUrl());
        e.setStatus(f.status());
        e.setShowRegister(!Boolean.FALSE.equals(f.showRegister()));   // left out: shown, as before
        e.setShowDonate(!Boolean.FALSE.equals(f.showDonate()));
    }
}
