package com.sevadesk;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sevadesk.platform.AppUser;
import com.sevadesk.platform.AppUserRepository;
import com.sevadesk.platform.TenantContext;
import com.sevadesk.platform.TenantRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Administrators import contacts from the CSV template: preview first, then save; existing contacts are enriched. */
class ContactImportTests extends PostgresTestBase {

    static final String SITE = "www.iskconsomerset.org";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired TenantRepository tenants;
    @Autowired AppUserRepository users;
    @Autowired PasswordEncoder encoder;
    @Autowired JdbcTemplate jdbc;

    String admin;
    String frontDesk;

    @BeforeEach
    void setUp() throws Exception {
        var t = tenants.findBySlugAndActiveTrue("iskconsomerset").orElseThrow();
        TenantContext.runAs(t.toRef(), () -> {
            for (var u : List.of(new String[]{"import-admin@test.local", "ADMIN"}, new String[]{"import-desk@test.local", "FRONT_DESK"})) {
                if (users.findByEmailIgnoreCase(u[0]).isEmpty()) {
                    users.save(new AppUser(u[0], encoder.encode("test-password-1"), "Tester", List.of(u[1])));
                }
            }
        });
        admin = login("import-admin@test.local");
        frontDesk = login("import-desk@test.local");
    }

    @Test
    void previewThenImportCreatesNewContactsAndOnlyFillsInExistingOnes() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 8);
        // an existing contact with a city that the file must not overwrite
        call(post("/api/contacts").contentType(MediaType.APPLICATION_JSON).content(
                "{\"firstName\":\"Lakshmi\",\"lastName\":\"Imp" + tag + "\",\"phone\":\"+1 908 555 " + tag.substring(0, 4).replaceAll("[^0-9]", "7") + "\",\"city\":\"Bengaluru\"}"),
                admin, 201);
        String existingPhone = jdbc.queryForObject("select phone from contact where last_name = ?", String.class, "Imp" + tag);

        String csv = String.join("\r\n",
                "First name *,Last name,Email,Phone,City,Birth date,Devotee status,Spouse name,OK to email,Notes,Membership ID",
                "Govinda,Imp" + tag + ",gov-" + tag + "@example.com,+1 732 555 0101,Edison,04/23/1985,Practicing,Radha,Yes,\"Likes kirtan, chanting\"",
                "Lakshmi,Imp" + tag + ",lak-" + tag + "@example.com," + existingPhone + ",Edison,,,,yes,",
                "Govinda,Imp" + tag + ",GOV-" + tag + "@EXAMPLE.COM,,,,,,,",
                ",NoFirst" + tag + ",,,,,,,,",
                "Bad,Date" + tag + ",,,,31/31/2020,,,,") + "\r\n";

        JsonNode preview = upload(csv, false, admin, 200);
        assertThat(preview.get("created").asInt()).isEqualTo(1);
        assertThat(preview.get("updated").asInt()).isEqualTo(1);           // Lakshmi gets her email
        assertThat(preview.get("unchanged").asInt()).isEqualTo(1);         // Govinda's repeat row
        assertThat(preview.get("skipped").asInt()).isEqualTo(2);
        assertThat(preview.get("problems").get(0).get("row").asInt()).isEqualTo(5);
        assertThat(preview.get("ignoredColumns").get(0).asText()).isEqualTo("Membership ID");
        assertThat(count("gov-" + tag + "@example.com")).isZero();          // a preview saves nothing

        JsonNode saved = upload(csv, true, admin, 200);
        assertThat(saved.get("saved").asBoolean()).isTrue();
        assertThat(count("gov-" + tag + "@example.com")).isEqualTo(1);
        var gov = jdbc.queryForMap("select birth_date, devotee_status, consent_email, consent_whatsapp, custom_fields::text cf from contact where email = ?",
                "gov-" + tag + "@example.com");
        assertThat(gov.get("birth_date").toString()).isEqualTo("1985-04-23");
        assertThat(gov.get("devotee_status")).isEqualTo("PRACTICING");
        assertThat(gov.get("consent_email")).isEqualTo(true);
        assertThat(gov.get("consent_whatsapp")).isEqualTo(true);           // no column in the file: Yes by default
        assertThat((String) gov.get("cf")).contains("Likes kirtan, chanting").contains("Radha");
        var lak = jdbc.queryForMap("select email, city from contact where last_name = ? and first_name = 'Lakshmi'", "Imp" + tag);
        assertThat(lak.get("email")).isEqualTo("lak-" + tag + "@example.com");
        assertThat(lak.get("city")).isEqualTo("Bengaluru");                // never overwritten

        // importing the same file again changes nothing
        JsonNode again = upload(csv, false, admin, 200);
        assertThat(again.get("created").asInt()).isZero();
        assertThat(again.get("updated").asInt()).isZero();
    }

    @Test
    void onlyAdministratorsImportAndBadFilesAreExplained() throws Exception {
        upload("First name\nA\n", false, frontDesk, 403);
        var template = mvc.perform(get("/api/contacts/import/template").with(host(SITE))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)).andReturn().getResponse();
        assertThat(template.getStatus()).isEqualTo(200);
        assertThat(template.getContentAsString(StandardCharsets.UTF_8)).contains("First name *,Last name,Email,Phone");
        assertThat(upload("Name,Mail\nA,b@c.com\n", false, admin, 400).get("detail").asText()).contains("First name");
        assertThat(upload("First name\n", false, admin, 400).get("detail").asText()).contains("no contacts");
    }

    private JsonNode upload(String csv, boolean save, String token, int expected) throws Exception {
        var file = new MockMultipartFile("file", "contacts.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));
        var res = mvc.perform(multipart("/api/contacts/import").file(file).param("save", String.valueOf(save)).with(host(SITE))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)).andReturn().getResponse();
        assertThat(res.getStatus()).as(res.getContentAsString()).isEqualTo(expected);
        String body = res.getContentAsString(StandardCharsets.UTF_8);
        return body.isBlank() ? null : json.readTree(body);
    }

    private void call(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder req, String token,
                      int expected) throws Exception {
        var res = mvc.perform(req.with(host(SITE)).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)).andReturn().getResponse();
        assertThat(res.getStatus()).as(res.getContentAsString()).isEqualTo(expected);
    }

    private int count(String email) {
        return jdbc.queryForObject("select count(*) from contact where lower(email) = lower(?)", Integer.class, email);
    }

    private String login(String email) throws Exception {
        var res = mvc.perform(post("/api/auth/login").with(host(SITE)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"%s\",\"password\":\"test-password-1\"}".formatted(email))).andReturn().getResponse();
        assertThat(res.getStatus()).isEqualTo(200);
        String c = res.getHeader(HttpHeaders.SET_COOKIE);
        return c.substring(c.indexOf('=') + 1, c.indexOf(';'));
    }
}
