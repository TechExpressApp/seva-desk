package com.sevadesk.website;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sevadesk.platform.Look;
import com.sevadesk.platform.Tenant;
import com.sevadesk.platform.TenantContext;
import com.sevadesk.platform.TenantRepository;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;

/** Admin -> Website settings -> Look and feel: the colours, fonts, corners and text size of the website and the app. */
@RestController
@RequestMapping("/api/website-settings/look")
@PreAuthorize("hasRole('ADMIN')")
class LookController {

    /** look: what is used now; changed: an administrator chose it; themes: ready-made colours, the temple's own first. */
    record LookSettings(Look look, boolean changed, List<Look.Theme> themes, List<String> headingFonts,
                        List<String> bodyFonts, String fontsUrl) {}

    private final TenantRepository tenants;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    LookController(TenantRepository tenants, JdbcTemplate jdbc, ObjectMapper json) {
        this.tenants = tenants;
        this.jdbc = jdbc;
        this.json = json;
    }

    @GetMapping
    LookSettings get() {
        Tenant t = tenants.findById(TenantContext.require().id()).orElseThrow();
        Look original = t.originalLook();
        var themes = new ArrayList<Look.Theme>();
        themes.add(new Look.Theme("Original", original.primaryColor(), original.accentColor(), original.softColor()));
        themes.addAll(Look.THEMES);
        return new LookSettings(t.look(), t.hasOwnLook(), themes, Look.HEADING_FONTS, Look.BODY_FONTS, Look.allFontsUrl());
    }

    @PutMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void save(@RequestBody Look look) throws JsonProcessingException {
        String problem = look.problem();
        if (problem != null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, problem);
        store(json.writeValueAsString(look.toMap()));
    }

    /** Back to the temple's original look. */
    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void reset() {
        store(null);
    }

    private void store(String look) {
        jdbc.update("update tenant set look = ?::jsonb where id = ?", look, TenantContext.require().id());
    }
}
