package com.sevadesk;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sevadesk.payments.OrderCheckout;
import com.sevadesk.platform.AppUser;
import com.sevadesk.platform.AppUserRepository;
import com.sevadesk.platform.Mailer;
import com.sevadesk.platform.TenantContext;
import com.sevadesk.platform.TenantRepository;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;

/** The gift shop: staff set up products and coupons, customers buy through Stripe, staff move orders along. */
class ShopTests extends PostgresTestBase {

    static final String SITE = "www.iskconsomerset.org";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired TenantRepository tenants;
    @Autowired AppUserRepository users;
    @Autowired PasswordEncoder encoder;
    @MockitoBean Mailer mailer;
    @MockitoBean OrderCheckout checkout;

    String shopStaff;
    String frontDesk;

    @BeforeEach
    void setUp() throws Exception {
        clearInvocations(mailer, checkout);
        when(mailer.send(anyString(), anyString(), anyString())).thenReturn(true);
        when(checkout.enabled()).thenReturn(true);
        when(checkout.start(any())).thenReturn(new OrderCheckout.Started("cs_test_" + UUID.randomUUID(), "https://checkout.stripe.test/pay"));
        var t = tenants.findBySlugAndActiveTrue("iskconsomerset").orElseThrow();
        TenantContext.runAs(t.toRef(), () -> {
            for (var u : List.of(new String[]{"shop-staff@test.local", "GIFT_SHOP"}, new String[]{"shop-desk@test.local", "FRONT_DESK"})) {
                if (users.findByEmailIgnoreCase(u[0]).isEmpty()) {
                    users.save(new AppUser(u[0], encoder.encode("test-password-1"), "Tester", List.of(u[1])));
                }
            }
        });
        shopStaff = login("shop-staff@test.local");
        frontDesk = login("shop-desk@test.local");
    }

    @Test
    void customersBuyPayAndFollowTheirOrderWhileStaffMoveItAlong() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        String name = "Japa bag " + tag;
        String productId = call(post("/api/shop/products"), shopStaff, """
                {"name":"%s","description":"Hand-stitched","price":10,"shippingCost":2,"stockQty":3,"active":true,"sortOrder":0}
                """.formatted(name), 201).get("id").asText();
        call(post("/api/shop/coupons"), shopStaff, "{\"code\":\"T" + tag + "\",\"percentOff\":20,\"active\":true}", 201);
        call(get("/api/shop/products"), frontDesk, null, 403);         // only gift shop staff and admins

        mvc.perform(get("/gift-shop").with(host(SITE))).andExpect(content().string(containsString(name)));
        mvc.perform(get("/").with(host(SITE))).andExpect(content().string(containsString("href=\"/gift-shop\"")));

        Cookie cart = mvc.perform(post("/gift-shop/cart/add").with(host(SITE)).param("productId", productId).param("quantity", "2"))
                .andExpect(redirectedUrl("/gift-shop/cart")).andReturn().getResponse().getCookie("SD_CART");
        String email = "buyer-" + tag.toLowerCase() + "@example.com";
        mvc.perform(checkout(cart, "pay", "SHIP", "T" + tag, email).param("line1", "1 Temple Rd").param("city", "Edison")
                        .param("state", "NJ").param("zip", "08817"))
                .andExpect(redirectedUrl("https://checkout.stripe.test/pay"));

        var payment = ArgumentCaptor.forClass(OrderCheckout.Payment.class);
        verify(checkout).start(payment.capture());
        assertThat(payment.getValue().lines()).extracting(OrderCheckout.Line::name, OrderCheckout.Line::quantity)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(name, 2), org.assertj.core.groups.Tuple.tuple("Shipping", 1));
        assertThat(payment.getValue().discount()).isEqualByComparingTo("4.00");      // 20% of $20
        String orderId = payment.getValue().reference();
        var order = somersetSql().queryForMap("select order_number, status, total, access_key from shop_order where id = ?::uuid", orderId);
        assertThat(order.get("status")).isEqualTo("PENDING_PAYMENT");
        assertThat((BigDecimal) order.get("total")).isEqualByComparingTo("20.00");     // 20 - 4 + 2×2 shipping
        String number = (String) order.get("order_number");

        // Stripe confirms the payment (twice, as it sometimes does): paid once, stock taken once, emails sent
        webhook(orderId, 2000);
        webhook(orderId, 2000);
        assertThat(somersetSql().queryForObject("select status from shop_order where id = ?::uuid", String.class, orderId)).isEqualTo("PAID");
        assertThat(stock(productId)).isEqualTo(1);
        assertThat(somersetSql().queryForObject("select times_used from shop_coupon where code = ?", Integer.class, "T" + tag)).isEqualTo(1);
        verify(mailer).send(eq(email), contains(number), contains("Thank you for your order"));

        mvc.perform(get("/gift-shop/thank-you").with(host(SITE)).param("order", number).param("key", (String) order.get("access_key")))
                .andExpect(content().string(containsString("Thank you for your order!")));
        mvc.perform(get("/gift-shop/thank-you").with(host(SITE)).param("order", number).param("key", "guess"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNotFound());

        call(put("/api/shop/orders/" + orderId + "/status"), shopStaff,
                "{\"status\":\"SHIPPED\",\"trackingNumber\":\"1Z999\",\"notifyCustomer\":true}", 200);
        verify(mailer).send(eq(email), contains("Shipped"), contains("1Z999"));

        // in the app, the buyer's own sign-in shows the order under "My orders"; someone else's shows nothing
        var t = tenants.findBySlugAndActiveTrue("iskconsomerset").orElseThrow();
        String other = "other-" + tag.toLowerCase() + "@example.com";
        TenantContext.runAs(t.toRef(), () -> {
            users.save(new AppUser(email, encoder.encode("test-password-1"), "Radha Devi", List.of()));
            users.save(new AppUser(other, encoder.encode("test-password-1"), "Someone Else", List.of()));
        });
        JsonNode mine = call(get("/api/me/orders"), login(email), null, 200);
        assertThat(mine.size()).isEqualTo(1);
        assertThat(mine.get(0).get("orderNumber").asText()).isEqualTo(number);
        assertThat(mine.get(0).get("statusLabel").asText()).isEqualTo("Shipped");
        assertThat(mine.get(0).get("trackingNumber").asText()).isEqualTo("1Z999");
        assertThat(mine.get(0).get("items").get(0).get("name").asText()).isEqualTo(name);
        assertThat(mine.get(0).get("total").decimalValue()).isEqualByComparingTo("20.00");
        assertThat(call(get("/api/me/orders"), login(other), null, 200).size()).isZero();

        // the customer signs in with an emailed link and sees the order
        clearInvocations(mailer);
        mvc.perform(post("/gift-shop/account/sign-in").with(host(SITE)).param("email", email))
                .andExpect(redirectedUrl("/gift-shop/account?sent"));
        var text = ArgumentCaptor.forClass(String.class);
        verify(mailer).send(eq(email), contains("Sign in"), text.capture());
        var link = Pattern.compile("token=([0-9a-f]+)").matcher(text.getValue());
        assertThat(link.find()).isTrue();
        Cookie session = mvc.perform(get("/gift-shop/account/verify").with(host(SITE)).param("token", link.group(1)))
                .andExpect(redirectedUrl("/gift-shop/account")).andReturn().getResponse().getCookie("SD_SHOP");
        mvc.perform(get("/gift-shop/account/verify").with(host(SITE)).param("token", link.group(1)))
                .andExpect(redirectedUrl("/gift-shop/account?expired"));              // links work once
        mvc.perform(get("/gift-shop/account").with(host(SITE)).cookie(session))
                .andExpect(content().string(containsString(number)))
                .andExpect(content().string(containsString("Shipped")));
        mvc.perform(get("/gift-shop/orders/" + number).with(host(SITE)))
                .andExpect(redirectedUrl("/gift-shop/account"));                     // not signed in

        // cancelling puts the items back; a cancelled order stays cancelled
        call(put("/api/shop/orders/" + orderId + "/status"), shopStaff, "{\"status\":\"CANCELLED\",\"notifyCustomer\":false}", 200);
        assertThat(stock(productId)).isEqualTo(3);
        call(put("/api/shop/orders/" + orderId + "/status"), shopStaff, "{\"status\":\"PAID\",\"notifyCustomer\":false}", 400);
        assertThat(somersetSql().queryForObject("select count(*) from donation where reference = ?", Integer.class,
                "pi_" + orderId.substring(0, 8))).isZero();                        // a purchase is not a donation
    }

    @Test
    void stockCouponAndAddressProblemsStopCheckout() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        String productId = call(post("/api/shop/products"), shopStaff, """
                {"name":"Deity poster %s","price":5,"shippingCost":1,"stockQty":1,"active":true,"sortOrder":0}
                """.formatted(tag), 201).get("id").asText();
        call(post("/api/shop/coupons"), shopStaff,
                "{\"code\":\"OLD" + tag + "\",\"percentOff\":50,\"active\":true,\"expiresOn\":\"2020-01-01\"}", 201);
        Cookie cart = mvc.perform(post("/gift-shop/cart/add").with(host(SITE)).param("productId", productId).param("quantity", "3"))
                .andReturn().getResponse().getCookie("SD_CART");

        mvc.perform(checkout(cart, "update", "PICKUP", null, "a@example.com"))
                .andExpect(content().string(containsString("Only 1 of Deity poster " + tag + " left")));
        mvc.perform(checkout(cart, "update", "PICKUP", "OLD" + tag, "a@example.com"))
                .andExpect(content().string(containsString("That coupon code has expired.")));
        mvc.perform(checkout(cart, "pay", "SHIP", null, "a@example.com"))
                .andExpect(content().string(containsString("Please enter the street address to ship to.")));
        mvc.perform(checkout(cart, "pay", "PICKUP", null, "a@example.com"))
                .andExpect(content().string(containsString("Only 1 of Deity poster")));
        verify(checkout, never()).start(any());

        // hidden products are not sold
        call(put("/api/shop/products/" + productId), shopStaff, """
                {"name":"Deity poster %s","price":5,"shippingCost":1,"stockQty":1,"active":false,"sortOrder":0}
                """.formatted(tag), 200);
        mvc.perform(get("/gift-shop").with(host(SITE))).andExpect(content().string(not(containsString("Deity poster " + tag))));
        verify(mailer, never()).send(anyString(), contains("Your order"), anyString());
        verify(checkout, atLeastOnce()).enabled();
    }

    @Test
    void mahaPrasadIsPreOrderedPaidOnlineAndPickedUpAtTheSundayFeast() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        String name = "Laddu box " + tag;
        String productId = call(post("/api/shop/products"), shopStaff, """
                {"name":"%s","price":6,"shippingCost":0,"stockQty":40,"active":true,"sortOrder":0,"category":"PRASAD"}
                """.formatted(name), 201).get("id").asText();
        var zone = tenants.findBySlugAndActiveTrue("iskconsomerset").orElseThrow().toRef().zone();
        var sunday = com.sevadesk.shop.PrasadPickup.sundayFor(java.time.ZonedDateTime.now(zone));
        String pickup = com.sevadesk.shop.PrasadPickup.describe(sunday);

        // shown on the Maha Prasad page with the pickup day, not with the books
        mvc.perform(get("/gift-shop/maha-prasad").with(host(SITE)))
                .andExpect(content().string(containsString(name)))
                .andExpect(content().string(containsString(com.sevadesk.shop.PrasadPickup.day(sunday))));
        mvc.perform(get("/gift-shop").with(host(SITE))).andExpect(content().string(not(containsString(name))));
        mvc.perform(get("/").with(host(SITE))).andExpect(content().string(containsString("href=\"/gift-shop/maha-prasad\"")));

        // in the cart it is a Sunday pickup: no shipping, even if "ship" is asked for without an address
        Cookie cart = mvc.perform(post("/gift-shop/cart/add").with(host(SITE)).param("productId", productId).param("quantity", "3"))
                .andReturn().getResponse().getCookie("SD_CART");
        mvc.perform(get("/gift-shop/cart").with(host(SITE)).cookie(cart))
                .andExpect(content().string(containsString(pickup)))
                .andExpect(content().string(not(containsString("Ship to home"))));
        String email = "prasad-" + tag.toLowerCase() + "@example.com";
        mvc.perform(checkout(cart, "pay", "SHIP", null, email)).andExpect(redirectedUrl("https://checkout.stripe.test/pay"));

        var payment = ArgumentCaptor.forClass(OrderCheckout.Payment.class);
        verify(checkout).start(payment.capture());
        String orderId = payment.getValue().reference();
        var order = somersetSql().queryForMap("select delivery, pickup_date, total from shop_order where id = ?::uuid", orderId);
        assertThat(order.get("delivery")).isEqualTo("PICKUP");
        assertThat(order.get("pickup_date").toString()).isEqualTo(sunday.toString());
        assertThat((BigDecimal) order.get("total")).isEqualByComparingTo("18.00");

        webhook(orderId, 1800);
        verify(mailer).send(eq(email), anyString(), contains(pickup));

        // the kitchen's list for that Sunday
        assertThat(call(get("/api/shop/prasad/pickups"), shopStaff, null, 200).toString()).contains(sunday.toString());
        JsonNode day = call(get("/api/shop/prasad/pickups/" + sunday), shopStaff, null, 200);
        assertThat(day.get("prepare").toString()).contains(name);
        int prepared = 0;
        for (JsonNode l : day.get("prepare")) if (l.get("productName").asText().equals(name)) prepared = l.get("quantity").asInt();
        assertThat(prepared).isEqualTo(3);
        assertThat(call(get("/api/shop/orders?pickup=" + sunday), shopStaff, null, 200).get("content").toString()).contains(email);
        assertThat(stock(productId)).isEqualTo(37);
    }

    private MockHttpServletRequestBuilder checkout(Cookie cart, String action, String delivery, String coupon, String email) {
        var req = post("/gift-shop/checkout").with(host(SITE)).cookie(cart).param("action", action)
                .param("delivery", delivery).param("name", "Radha Devi").param("email", email).param("phone", "732 555 0100");
        if (coupon != null) req.param("coupon", coupon);
        return req;
    }

    private void webhook(String orderId, long amountCents) throws Exception {
        String payload = json.writeValueAsString(java.util.Map.of("id", "evt_" + UUID.randomUUID(),
                "type", "checkout.session.completed", "created", Instant.now().getEpochSecond(),
                "data", java.util.Map.of("object", java.util.Map.of("id", "cs_test_shop", "mode", "payment",
                        "payment_status", "paid", "payment_intent", "pi_" + orderId.substring(0, 8),
                        "amount_total", amountCents,
                        "metadata", java.util.Map.of("tenant", "iskconsomerset", "kind", "shop", "reference", orderId)))));
        long t = Instant.now().getEpochSecond();
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("whsec_test_secret".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sig = HexFormat.of().formatHex(mac.doFinal((t + "." + payload).getBytes(StandardCharsets.UTF_8)));
        int status = mvc.perform(post("/api/public/stripe/webhook").with(host(SITE)).contentType(MediaType.APPLICATION_JSON)
                .header("Stripe-Signature", "t=" + t + ",v1=" + sig).content(payload)).andReturn().getResponse().getStatus();
        assertThat(status).isEqualTo(200);
    }

    private int stock(String productId) {
        return somersetSql().queryForObject("select stock_qty from shop_product where id = ?::uuid", Integer.class, productId);
    }

    private String login(String email) throws Exception {
        var res = mvc.perform(post("/api/auth/login").with(host(SITE)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"%s\",\"password\":\"test-password-1\"}".formatted(email))).andReturn().getResponse();
        assertThat(res.getStatus()).isEqualTo(200);
        String c = res.getHeader(HttpHeaders.SET_COOKIE);
        return c.substring(c.indexOf('=') + 1, c.indexOf(';'));
    }

    private JsonNode call(MockHttpServletRequestBuilder req, String token, String body, int expected) throws Exception {
        req.with(host(SITE)).header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        if (body != null) req.contentType(MediaType.APPLICATION_JSON).content(body);
        var res = mvc.perform(req).andReturn().getResponse();
        assertThat(res.getStatus()).as(req + " → " + res.getContentAsString()).isEqualTo(expected);
        String s = res.getContentAsString();
        return s.isBlank() ? null : json.readTree(s);
    }
}
