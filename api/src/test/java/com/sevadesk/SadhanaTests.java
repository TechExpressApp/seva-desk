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
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.YearMonth;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** The monthly sadhana form: updates or creates the contact, keeps one report a month, and only admins read them. */
class SadhanaTests extends PostgresTestBase {

    static final String SITE = "www.iskconsomerset.org";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired TenantRepository tenants;
    @Autowired AppUserRepository users;
    @Autowired PasswordEncoder encoder;

    /** Letters only, so each test has its own people */
    final String tag = UUID.randomUUID().toString().replaceAll("[^a-f]", "") + (char) ('a' + (int) (Math.random() * 26))
            + Long.toString(System.nanoTime(), 36);
    YearMonth now;

    @BeforeEach
    void setUp() {
        now = YearMonth.now(somerset().zone());
    }

    @Test
    void theFormOpensOnTheCurrentMonth() throws Exception {
        var res = mvc.perform(get("/sadhana").with(host(SITE))).andReturn().getResponse();
        assertThat(res.getStatus()).isEqualTo(200);
        assertThat(res.getContentAsString())
                .contains("value=\"" + now.getMonthValue() + "\" selected=\"selected\"")
                .contains("value=\"" + now.getYear() + "\" selected=\"selected\"")
                .contains("Second Initiation").contains("Shelter").contains("name=\"feelsBliss\"")
                .contains("bliss in Krishna consciousness");
        assertThat(mvc.perform(get("/").with(host(SITE))).andReturn().getResponse().getContentAsString())
                .contains("href=\"/sadhana\"").contains("Monthly Sadhana Report");
    }

    @Test
    void anUnknownDevoteeBecomesAContactAndSendingAgainReplacesTheReport() throws Exception {
        var f = form("New" + tag, "Devotee", "new-" + tag + "@example.com");
        f.put("assistance", "Please call me");
        assertThat(send(f).getRedirectedUrl()).isEqualTo("/sadhana?sent");
        f.put("rounds", "8");
        f.put("status", "FIRST_INITIATED");
        f.put("initiatedName", "Nitai Das");
        send(f);

        var c = contacts("new-" + tag + "@example.com");
        assertThat(c).hasSize(1);
        assertThat(c.getFirst()).containsEntry("devotee_status", "FIRST_INITIATED").containsEntry("initiated_name", "Nitai Das");
        var mine = reports("New" + tag);
        assertThat(mine).hasSize(1);
        assertThat(mine.getFirst().get("rounds").asInt()).isEqualTo(8);
        assertThat(mine.getFirst().get("assistance").asText()).isEqualTo("Please call me");
        assertThat(mine.getFirst().get("contactId").asText()).isEqualTo(c.getFirst().get("id").toString());
    }

    @Test
    void theSameEmailUpdatesTheContact() throws Exception {
        String id = contact("Gopal" + tag, "Oldname", "gopal-" + tag + "@example.com", "111 111 1111");
        send(form("gopal" + tag, "Newname", "GOPAL-" + tag + "@example.com"));
        var c = contacts("gopal-" + tag + "@example.com");
        assertThat(c).hasSize(1);
        assertThat(c.getFirst().get("id")).hasToString(id);
        assertThat(c.getFirst()).containsEntry("last_name", "Newname").containsEntry("phone", "732 555 0100")
                .containsEntry("devotee_status", "SHELTER");
    }

    @Test
    void theSameNameUpdatesTheContactButNeverReplacesItsEmail() throws Exception {
        String id = contact("Radha" + tag, "Patel", "radha-" + tag + "@example.com", "111 111 1111");
        send(form("Radha" + tag, "Patel", "other-" + tag + "@example.com"));
        assertThat(contacts("other-" + tag + "@example.com")).isEmpty();
        var c = contacts("radha-" + tag + "@example.com").getFirst();
        assertThat(c).containsEntry("devotee_status", "SHELTER").containsEntry("phone", "111 111 1111");
        var r = reports("Radha" + tag).getFirst();
        assertThat(r.get("contactId").asText()).isEqualTo(id);
        assertThat(r.get("email").asText()).isEqualTo("other-" + tag + "@example.com");

        // no email on the contact yet: filled in
        String noEmail = contact("Sita" + tag, "Patel", null, null);
        send(form("Sita" + tag, "Patel", "sita-" + tag + "@example.com"));
        assertThat(contacts("sita-" + tag + "@example.com").getFirst().get("id")).hasToString(noEmail);
    }

    @Test
    void aFamilySharingAnEmailKeepsAReportEach() throws Exception {
        String email = "family-" + tag + "@example.com";
        contact("Arjun" + tag, "Rao", email, null);
        send(form("Arjun" + tag, "Rao", email));
        send(form("Subhadra" + tag, "Rao", email));
        assertThat(contacts(email)).hasSize(1);
        assertThat(contacts(email).getFirst()).containsEntry("first_name", "Arjun" + tag);
        assertThat(reports("Arjun" + tag)).hasSize(1);
        assertThat(reports("Subhadra" + tag)).hasSize(1);
    }

    @Test
    void wrongOrMissingAnswersAreExplainedAndNothingIsSaved() throws Exception {
        String email = "bad-" + tag + "@example.com";
        for (var wrong : List.of(Map.entry("rounds", "5"), Map.entry("status", "VISITOR"), Map.entry("phone", "abc"),
                Map.entry("feelsBliss", ""), Map.entry("lastName", " "), Map.entry("year", "" + (now.getYear() + 1)))) {
            var f = form("Bad" + tag, "Devotee", email);
            f.put(wrong.getKey(), wrong.getValue());
            var res = send(f);
            assertThat(res.getStatus()).as(wrong.toString()).isEqualTo(422);
            assertThat(res.getContentAsString()).contains("role=\"alert\"").contains("Bad" + tag);
        }
        var bot = form("Bad" + tag, "Devotee", email);
        bot.put("website", "http://spam.example");
        send(bot);
        assertThat(contacts(email)).isEmpty();
    }

    @Test
    void onlyAdministratorsReadReportsAndMergingMovesThem() throws Exception {
        String url = "/api/sadhana-reports?year=" + now.getYear() + "&month=" + now.getMonthValue();
        call(get(url), null, null, 401);
        call(get(url), staff("sadhana-desk@test.local", "FRONT_DESK"), null, 403);

        String keep = contact("Keep" + tag, "Das", "keep-" + tag + "@example.com", null);
        send(form("Dup" + tag, "Das", "dup-" + tag + "@example.com"));
        String dup = reports("Dup" + tag).getFirst().get("contactId").asText();
        call(post("/api/contacts/" + keep + "/merge"), admin(), "{\"otherId\":\"" + dup + "\"}", 200);
        var r = reports("Dup" + tag).getFirst();
        assertThat(r.get("contactId").asText()).isEqualTo(keep);

        call(delete("/api/sadhana-reports/" + r.get("id").asText()), admin(), null, 204);
        assertThat(reports("Dup" + tag)).isEmpty();
    }

    // ---- helpers ----

    private Map<String, String> form(String first, String last, String email) {
        return new HashMap<>(Map.ofEntries(Map.entry("month", "" + now.getMonthValue()), Map.entry("year", "" + now.getYear()),
                Map.entry("firstName", first), Map.entry("lastName", last), Map.entry("status", "SHELTER"),
                Map.entry("email", email), Map.entry("phone", "732 555 0100"), Map.entry("rounds", "16"),
                Map.entry("makesUpRounds", "yes"), Map.entry("followsPrinciples", "yes"), Map.entry("offersBhoga", "no"),
                Map.entry("bhogaDifficulty", "Travelling for work"), Map.entry("readsDaily", "yes"),
                Map.entry("feelsBliss", "yes")));
    }

    private MockHttpServletResponse send(Map<String, String> f) throws Exception {
        var req = post("/sadhana").with(host(SITE)).with(r -> { r.setRemoteAddr("10.9." + (tag.hashCode() & 255) + "." + (int) (Math.random() * 250)); return r; });
        f.forEach(req::param);
        return mvc.perform(req).andReturn().getResponse();
    }

    private String contact(String first, String last, String email, String phone) {
        return somersetSql().queryForObject("insert into contact (id, tenant_id, first_name, last_name, email, phone) "
                + "values (gen_random_uuid(), ?, ?, ?, ?, ?) returning id", UUID.class, somerset().id(), first, last, email, phone).toString();
    }

    private List<Map<String, Object>> contacts(String email) {
        return somersetSql().queryForList("select * from contact where lower(email) = ?", email);
    }

    private List<JsonNode> reports(String firstName) throws Exception {
        var all = call(get("/api/sadhana-reports?year=" + now.getYear() + "&month=" + now.getMonthValue()), admin(), null, 200);
        return StreamSupport.stream(all.spliterator(), false).filter(r -> firstName.equals(r.get("firstName").asText())).toList();
    }

    private String admin() throws Exception {
        return staff("sadhana-admin@test.local", "ADMIN");
    }

    private TenantContext.TenantRef somerset() {
        return tenants.findBySlugAndActiveTrue("iskconsomerset").orElseThrow().toRef();
    }

    private String staff(String email, String role) throws Exception {
        TenantContext.runAs(somerset(), () -> {
            if (users.findByEmailIgnoreCase(email).isEmpty()) {
                users.save(new AppUser(email, encoder.encode("sadhana-password-1"), "Tester", List.of(role)));
            }
        });
        var res = mvc.perform(post("/api/auth/login").with(host(SITE)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"%s\",\"password\":\"sadhana-password-1\"}".formatted(email))).andReturn().getResponse();
        String c = res.getHeader(HttpHeaders.SET_COOKIE);
        return c.substring(c.indexOf('=') + 1, c.indexOf(';'));
    }

    private JsonNode call(MockHttpServletRequestBuilder req, String token, String body, int expected) throws Exception {
        req.with(host(SITE));
        if (token != null) req.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        if (body != null) req.contentType(MediaType.APPLICATION_JSON).content(body);
        var res = mvc.perform(req).andReturn().getResponse();
        assertThat(res.getStatus()).as(res.getContentAsString()).isEqualTo(expected);
        String text = res.getContentAsString();
        return text.isBlank() ? json.nullNode() : json.readTree(text);
    }
}
