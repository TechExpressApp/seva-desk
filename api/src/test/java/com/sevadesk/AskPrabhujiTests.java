package com.sevadesk;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sevadesk.platform.TenantRepository;
import com.sevadesk.website.AskPrabhuji;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The website's "Ask Prabhuji" box and /api/public/chat (Claude itself is replaced by a mock). */
class AskPrabhujiTests extends PostgresTestBase {

    static final String SITE = "www.iskconsomerset.org";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired TenantRepository tenants;
    @MockitoBean AskPrabhuji prabhuji;

    @BeforeEach
    void configured() {
        when(prabhuji.enabled()).thenReturn(true);
    }

    @AfterEach
    void forgetVisitors() {
        templeSql("iskconsomerset").update("delete from chat_visitor");
    }

    @Test
    void everyPageHasTheBoxOnlyWhenAnApiKeyIsConfigured() throws Exception {
        mvc.perform(get("/").with(host(SITE)))
                .andExpect(content().string(containsString("data-chat")))
                .andExpect(content().string(containsString("Ask Prabhuji")))
                .andExpect(content().string(containsString("Before we begin")))
                .andExpect(content().string(containsString("Who is Krishna?")))
                .andExpect(content().string(containsString("/site/chat.js")));
        mvc.perform(get("/bhakti-vriksha").with(host(SITE))).andExpect(content().string(containsString("data-chat")));
        // the box's title bar appears once, inside the box (not copied into the page header)
        String home = mvc.perform(get("/").with(host(SITE))).andReturn().getResponse().getContentAsString();
        assertThat(home.split("class=\"chat-head\"", -1)).hasSize(2);

        String visitor = signIn("Radha Devi", "radha@example.org", null);
        when(prabhuji.enabled()).thenReturn(false);
        mvc.perform(get("/").with(host(SITE))).andExpect(content().string(not(containsString("data-chat"))));
        mvc.perform(post("/api/public/chat").with(host(SITE)).contentType(MediaType.APPLICATION_JSON)
                        .content(question(visitor, "Who is Krishna?")))
                .andExpect(status().isServiceUnavailable());
    }

    @Test
    void visitorsGiveTheirNameAndEmailOrWhatsappAndTheSamePersonIsRecognised() throws Exception {
        for (String bad : List.of("{}", "{\"fullName\":\"Radha Devi\"}", "{\"fullName\":\"R\",\"email\":\"r@example.org\"}",
                "{\"fullName\":\"Radha Devi\",\"email\":\"not-an-email\"}", "{\"fullName\":\"Radha Devi\",\"whatsapp\":\"12\"}",
                "{\"fullName\":\"Radha Devi\",\"email\":\"r@example.org\",\"website\":\"http://spam\"}")) {
            mvc.perform(post("/api/public/chat/visitor").with(host(SITE)).contentType(MediaType.APPLICATION_JSON).content(bad))
                    .andExpect(status().isBadRequest());
        }
        String byEmail = signIn("Radha  Devi", "Radha@Example.org", null);
        String byWhatsapp = signIn("Govinda Das", null, "+1 (732) 555-0100");
        assertThat(signIn("Radha Devi", "radha@example.org", null)).isEqualTo(byEmail);
        assertThat(signIn("Govinda Das", null, "+17325550100")).isEqualTo(byWhatsapp);
        assertThat(byEmail).isNotEqualTo(byWhatsapp);
        assertThat(templeSql("iskconsomerset").queryForList("select full_name from chat_visitor order by full_name", String.class))
                .containsExactly("Govinda Das", "Radha Devi");

        // questions need a known visitor
        mvc.perform(post("/api/public/chat").with(host(SITE)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"messages\":[{\"role\":\"user\",\"text\":\"Hi\"}]}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.signIn").value(true));
        mvc.perform(post("/api/public/chat").with(host(SITE)).contentType(MediaType.APPLICATION_JSON)
                        .content(question("00000000-0000-0000-0000-000000000000", "Hi")))
                .andExpect(status().isUnauthorized());
        verify(prabhuji, never()).ask(anyString(), anyString(), anyString(), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void questionsAreAnsweredFromTheTemplesWebsiteAndCountedWithTheirCost() throws Exception {
        when(prabhuji.ask(anyString(), anyString(), anyString(), any())).thenReturn(new AskPrabhuji.Reply(
                "Krishna is the Supreme Personality of Godhead.\n\nReference: [Bg. 7.7](https://vedabase.io/en/library/bg/7/7/)",
                List.of(new AskPrabhuji.Source("Bhagavad-gita 10.8", "https://vedabase.io/en/library/bg/10/8/")), 42_000));
        String visitor = signIn("Radha Devi", "radha@example.org", null);

        mvc.perform(post("/api/public/chat").with(host(SITE)).header("Origin", "https://" + SITE)
                        .contentType(MediaType.APPLICATION_JSON).content("""
                            {"visitor":"%s","messages":[{"role":"user","text":"Hello"},{"role":"assistant","text":"Hare Krishna!"},
                                         {"role":"user","text":"Who is Krishna?"}]}""".formatted(visitor)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value(containsString("Supreme Personality of Godhead")))
                .andExpect(jsonPath("$.sources[0].url").value("https://vedabase.io/en/library/bg/10/8/"))
                .andExpect(jsonPath("$.questionsLeft").value(24));

        ArgumentCaptor<String> website = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> today = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<List<AskPrabhuji.Turn>> turns = ArgumentCaptor.forClass(List.class);
        verify(prabhuji).ask(eq("ISKCON Somerset"), website.capture(), today.capture(), turns.capture());
        assertThat(website.getValue()).contains("Sunday Love Feast").contains("(/bhakti-vriksha)").doesNotContain("<p>");
        assertThat(today.getValue()).startsWith("Today is ").contains("Upcoming events");
        assertThat(turns.getValue()).extracting(AskPrabhuji.Turn::text).containsExactly("Hello", "Hare Krishna!", "Who is Krishna?");

        var usage = templeSql("iskconsomerset").queryForMap("select questions, cost_micros from chat_usage");
        assertThat(usage).containsEntry("questions", 1).containsEntry("cost_micros", 42_000L);
    }

    @Test
    void eachPersonMayAsk25QuestionsADay() throws Exception {
        String visitor = signIn("Radha Devi", "radha@example.org", null);
        templeSql("iskconsomerset").update("""
                insert into chat_usage (tenant_id, visitor_id, day, questions, cost_micros)
                select tenant_id, id, ?, 25, 0 from chat_visitor where id = ?::uuid""", today(), visitor);
        mvc.perform(post("/api/public/chat").with(host(SITE)).contentType(MediaType.APPLICATION_JSON)
                        .content(question(visitor, "One more?")))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.answer").value(containsString("25 questions a day")))
                .andExpect(jsonPath("$.questionsLeft").value(0));
        // signing in again doesn't reset it
        mvc.perform(post("/api/public/chat/visitor").with(host(SITE)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"Radha Devi\",\"email\":\"radha@example.org\"}"))
                .andExpect(jsonPath("$.questionsLeft").value(0));
        verify(prabhuji, never()).ask(anyString(), anyString(), anyString(), any());
    }

    @Test
    void questionsStopForTheDayWhenTheTemplesBudgetIsSpent() throws Exception {
        String spender = signIn("Govinda Das", null, "+17325550100");
        String visitor = signIn("Radha Devi", "radha@example.org", null);
        templeSql("iskconsomerset").update("""
                insert into chat_usage (tenant_id, visitor_id, day, questions, cost_micros)
                select tenant_id, id, ?, 12, 950000 from chat_visitor where id = ?::uuid""", today(), spender);
        mvc.perform(post("/api/public/chat").with(host(SITE)).contentType(MediaType.APPLICATION_JSON)
                        .content(question(visitor, "Who is Krishna?")))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.answer").value(containsString("come back tomorrow")));
        verify(prabhuji, never()).ask(anyString(), anyString(), anyString(), any());
    }

    @Test
    void emptyLongAndCrossSiteQuestionsAreRefusedWithoutAskingClaude() throws Exception {
        String visitor = signIn("Radha Devi", "radha@example.org", null);
        mvc.perform(post("/api/public/chat").with(host(SITE)).contentType(MediaType.APPLICATION_JSON)
                        .content(question(visitor, "   ")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.answer").value(containsString("500 characters")));
        mvc.perform(post("/api/public/chat").with(host(SITE)).contentType(MediaType.APPLICATION_JSON)
                        .content(question(visitor, "a".repeat(501))))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/public/chat").with(host(SITE)).header("Origin", "https://evil.example")
                        .contentType(MediaType.APPLICATION_JSON).content(question(visitor, "Hi")))
                .andExpect(status().isForbidden());
        verify(prabhuji, never()).ask(anyString(), anyString(), anyString(), any());
    }

    @Test
    void whenClaudeCannotBeReachedTheVisitorIsAskedToTryLater() throws Exception {
        when(prabhuji.ask(anyString(), anyString(), anyString(), any()))
                .thenThrow(new AskPrabhuji.Unavailable("timeout", null, 0));
        String visitor = signIn("Radha Devi", "radha@example.org", null);
        mvc.perform(post("/api/public/chat").with(host(SITE)).contentType(MediaType.APPLICATION_JSON)
                        .content(question(visitor, "When is the Sunday feast?")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.answer").value(containsString("try again")));
        assertThat(templeSql("iskconsomerset").queryForObject("select count(*) from chat_usage", Integer.class)).isZero();
    }

    private String signIn(String name, String email, String whatsapp) throws Exception {
        var body = new java.util.LinkedHashMap<String, String>();
        body.put("fullName", name);
        body.put("email", email);
        body.put("whatsapp", whatsapp);
        String res = mvc.perform(post("/api/public/chat/visitor").with(host(SITE)).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.questionsLeft").isNumber())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(res).get("visitor").asText();
    }

    private String question(String visitor, String text) throws Exception {
        return json.writeValueAsString(java.util.Map.of("visitor", visitor,
                "messages", List.of(java.util.Map.of("role", "user", "text", text))));
    }

    private LocalDate today() {
        var t = tenants.findBySlugAndActiveTrue("iskconsomerset").orElseThrow();
        return LocalDate.now(ZoneId.of(t.getTimeZone()));
    }
}
