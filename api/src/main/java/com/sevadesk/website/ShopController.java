package com.sevadesk.website;

import com.sevadesk.payments.GiftCheckout;
import com.sevadesk.platform.TenantContext;
import com.sevadesk.shop.CustomerSessions;
import com.sevadesk.shop.Shop;
import com.sevadesk.shop.ShopOrder;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * The public shop: /gift-shop (books and devotional items), /gift-shop/maha-prasad (Sunday pre-orders), /gift-shop/cart (cart and checkout), Stripe payment, the thank-you
 * page, and /gift-shop/account where customers sign in with an emailed link to follow their orders.
 * The cart lives in a cookie (product ids and quantities only); prices and stock are always checked on the server.
 */
@Controller
class ShopController {

    private static final Logger log = LoggerFactory.getLogger(ShopController.class);
    static final String CART_COOKIE = "SD_CART";
    private static final int MAX_CART_LINES = 30;
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final Pattern PHONE = Pattern.compile("^\\+?[0-9 ()\\-.]{7,40}$");
    private static final Pattern ZIP = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9 -]{2,9}$");
    static final List<String> CHECKOUT_FIELDS = List.of("name", "email", "phone", "delivery", "coupon",
            "line1", "line2", "city", "state", "zip");

    /** Formats amounts in the temple's currency, for the templates: ${money.of(x)} */
    public static final class Money {
        private final NumberFormat format;
        Money(String currency) {
            format = NumberFormat.getCurrencyInstance(Locale.US);
            format.setCurrency(Currency.getInstance(currency));
        }
        public String of(BigDecimal amount) { return amount == null ? "" : format.format(amount); }
    }

    private final Shop shop;
    private final CustomerSessions sessions;
    private final boolean secureCookies;

    ShopController(Shop shop, CustomerSessions sessions, @Value("${sevadesk.cookie.secure:true}") boolean secureCookies) {
        this.shop = shop;
        this.sessions = sessions;
        this.secureCookies = secureCookies;
    }

    @ModelAttribute
    void common(Model model, HttpServletRequest request) {
        model.addAttribute("money", new Money(TenantContext.require().currency()));
        model.addAttribute("cartCount", readCart(request).stream().mapToInt(Shop.CartLine::quantity).sum());
        model.addAttribute("customerEmail", signedIn(request));
    }

    // ---- browsing and the cart -------------------------------------------------------------------------------

    @GetMapping("/gift-shop")
    String shopPage(Model model) {
        model.addAttribute("products", shop.catalogue(com.sevadesk.shop.Product.Category.GIFT));
        model.addAttribute("prasad", false);
        return "site/shop";
    }

    /** Maha Prasad snacks, pre-ordered and paid online, collected at the temple at the Sunday feast. */
    @GetMapping("/gift-shop/maha-prasad")
    String prasadPage(Model model) {
        var sunday = shop.nextPrasadPickup();
        model.addAttribute("products", shop.catalogue(com.sevadesk.shop.Product.Category.PRASAD));
        model.addAttribute("prasad", true);
        model.addAttribute("pickupDay", com.sevadesk.shop.PrasadPickup.day(sunday));
        model.addAttribute("pickupTime", com.sevadesk.shop.PrasadPickup.PICKUP_TIME);
        model.addAttribute("cutoff", com.sevadesk.shop.PrasadPickup.CUTOFF);
        return "site/shop";
    }

    @PostMapping("/gift-shop/cart/add")
    String add(@RequestParam UUID productId, @RequestParam(defaultValue = "1") int quantity,
               HttpServletRequest request, HttpServletResponse response) {
        var cart = new LinkedHashMap<UUID, Integer>();
        readCart(request).forEach(l -> cart.put(l.productId(), l.quantity()));
        cart.merge(productId, Math.max(1, Math.min(quantity, Shop.MAX_QTY_PER_LINE)), (a, b) -> Math.min(a + b, Shop.MAX_QTY_PER_LINE));
        writeCart(response, cart);
        return "redirect:/gift-shop/cart";
    }

    @PostMapping("/gift-shop/cart/update")
    String update(@RequestParam UUID productId, @RequestParam int quantity,
                  HttpServletRequest request, HttpServletResponse response) {
        var cart = new LinkedHashMap<UUID, Integer>();
        readCart(request).forEach(l -> cart.put(l.productId(), l.quantity()));
        if (quantity <= 0) cart.remove(productId);
        else cart.put(productId, Math.min(quantity, Shop.MAX_QTY_PER_LINE));
        writeCart(response, cart);
        return "redirect:/gift-shop/cart";
    }

    @GetMapping("/gift-shop/cart")
    String cart(Model model, HttpServletRequest request, @RequestParam(required = false) String cancelled) {
        Map<String, String> v = new LinkedHashMap<>();
        CHECKOUT_FIELDS.forEach(f -> v.put(f, null));
        v.put("delivery", "PICKUP");
        String email = signedIn(request);
        if (email != null) v.put("email", email);
        model.addAttribute("cancelled", cancelled != null);
        return showCart(model, request, v, null);
    }

    /** "Update total" re-prices the cart (delivery choice, coupon); "Pay" places the order and opens Stripe. */
    @PostMapping("/gift-shop/checkout")
    String checkout(@RequestParam Map<String, String> params, Model model, HttpServletRequest request) {
        Map<String, String> v = new LinkedHashMap<>();
        for (String f : CHECKOUT_FIELDS) v.put(f, clean(params.get(f), f.equals("email") ? 254 : 200));
        if (!"SHIP".equals(v.get("delivery"))) v.put("delivery", "PICKUP");
        if (!"pay".equals(params.get("action"))) return showCart(model, request, v, null);

        // an order with Maha Prasad is always picked up at the temple, so no shipping address is needed
        if (shop.quote(readCart(request), ShopOrder.Delivery.PICKUP, null).hasPrasad()) v.put("delivery", "PICKUP");
        String error = validate(v);
        if (error != null) return showCart(model, request, v, error);
        try {
            String url = shop.placeOrder(readCart(request), ShopOrder.Delivery.valueOf(v.get("delivery")), v.get("coupon"),
                    new Shop.Customer(v.get("name"), v.get("email"), v.get("phone")),
                    new Shop.ShipTo(v.get("line1"), v.get("line2"), v.get("city"), v.get("state"), v.get("zip")),
                    (String) model.getAttribute("baseUrl"));
            return "redirect:" + url;
        } catch (Shop.ShopProblem | GiftCheckout.PaymentsUnavailable e) {
            return showCart(model, request, v, e.getMessage());
        }
    }

    private String showCart(Model model, HttpServletRequest request, Map<String, String> v, String error) {
        var quote = shop.quote(readCart(request), ShopOrder.Delivery.valueOf(v.get("delivery")), v.get("coupon"));
        model.addAttribute("quote", quote);
        model.addAttribute("v", v);
        model.addAttribute("error", error);
        model.addAttribute("paymentsEnabled", shop.paymentsEnabled());
        model.addAttribute("testMode", shop.testMode());
        return "site/shop-cart";
    }

    // ---- after paying, and the customer's orders --------------------------------------------------------------

    @GetMapping("/gift-shop/thank-you")
    String thankYou(@RequestParam(required = false) String order, @RequestParam(required = false) String key,
                    Model model, HttpServletResponse response) {
        var o = shop.orderWithKey(order, key);
        if (o.isEmpty()) return notFound(response);
        writeCart(response, Map.of());                 // the order is placed: empty the cart
        model.addAttribute("order", o.get());
        model.addAttribute("justPaid", true);
        return "site/shop-order";
    }

    @GetMapping("/gift-shop/account")
    String account(Model model, HttpServletRequest request, @RequestParam(required = false) String sent,
                   @RequestParam(required = false) String expired) {
        String email = signedIn(request);
        if (email != null) model.addAttribute("orders", shop.ordersFor(email));
        model.addAttribute("sent", sent != null);
        model.addAttribute("expired", expired != null);
        return "site/shop-account";
    }

    @PostMapping("/gift-shop/account/sign-in")
    String signIn(@RequestParam(required = false) String email, Model model) {
        String e = clean(email, 254);
        if (e == null || !EMAIL.matcher(e).matches()) return "redirect:/gift-shop/account?sent";
        shop.sendSignInLink(e, (String) model.getAttribute("baseUrl"));
        return "redirect:/gift-shop/account?sent";
    }

    @GetMapping("/gift-shop/account/verify")
    String verify(@RequestParam(required = false) String token, HttpServletResponse response) {
        var email = shop.useSignInLink(token);
        if (email.isEmpty()) return "redirect:/gift-shop/account?expired";
        response.addHeader(HttpHeaders.SET_COOKIE, cookie(CustomerSessions.COOKIE, sessions.create(email.get()),
                CustomerSessions.TTL).toString());
        return "redirect:/gift-shop/account";
    }

    @PostMapping("/gift-shop/account/sign-out")
    String signOut(HttpServletResponse response) {
        response.addHeader(HttpHeaders.SET_COOKIE, cookie(CustomerSessions.COOKIE, "", Duration.ZERO).toString());
        return "redirect:/gift-shop";
    }

    @GetMapping("/gift-shop/orders/{number}")
    String order(@PathVariable String number, Model model, HttpServletRequest request, HttpServletResponse response) {
        String email = signedIn(request);
        if (email == null) return "redirect:/gift-shop/account";
        var o = shop.orderFor(email, clean(number, 20));
        if (o.isEmpty()) return notFound(response);
        model.addAttribute("order", o.get());
        model.addAttribute("justPaid", false);
        return "site/shop-order";
    }

    @GetMapping("/gift-shop/photos/{productId}")
    ResponseEntity<byte[]> photo(@PathVariable UUID productId) {
        return shop.photo(productId)
                .map(p -> ResponseEntity.ok()
                        .contentType(MediaType.parseMediaType(p.contentType()))
                        // the URL carries a version number that changes with every upload
                        .cacheControl(CacheControl.maxAge(365, TimeUnit.DAYS).cachePublic().immutable())
                        .header("X-Content-Type-Options", "nosniff")
                        .body(p.data()))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    // ---- helpers ---------------------------------------------------------------------------------------------

    private static String validate(Map<String, String> v) {
        if (v.get("name") == null) return "Please enter your name.";
        if (v.get("email") == null || !EMAIL.matcher(v.get("email")).matches()) return "Please enter a valid email address.";
        if (v.get("phone") == null || !PHONE.matcher(v.get("phone")).matches()) return "Please enter your phone number.";
        if ("SHIP".equals(v.get("delivery"))) {
            if (v.get("line1") == null) return "Please enter the street address to ship to.";
            if (v.get("city") == null || v.get("state") == null) return "Please enter the city and state to ship to.";
            if (v.get("zip") == null || !ZIP.matcher(v.get("zip")).matches()) return "Please enter a valid ZIP code.";
        }
        return null;
    }

    private String signedIn(HttpServletRequest request) {
        return sessions.email(cookieValue(request, CustomerSessions.COOKIE)).orElse(null);
    }

    static List<Shop.CartLine> readCart(HttpServletRequest request) {
        String raw = cookieValue(request, CART_COOKIE);
        List<Shop.CartLine> lines = new ArrayList<>();
        if (raw == null || raw.isBlank()) return lines;
        for (String part : raw.split("\\.")) {
            int colon = part.indexOf(':');
            if (colon < 0 || lines.size() >= MAX_CART_LINES) continue;
            try {
                int qty = Integer.parseInt(part.substring(colon + 1));
                if (qty > 0) lines.add(new Shop.CartLine(UUID.fromString(part.substring(0, colon)), Math.min(qty, Shop.MAX_QTY_PER_LINE)));
            } catch (IllegalArgumentException ignored) {
                // a damaged cookie just loses that line
            }
        }
        return lines;
    }

    private void writeCart(HttpServletResponse response, Map<UUID, Integer> cart) {
        StringBuilder s = new StringBuilder();
        cart.entrySet().stream().limit(MAX_CART_LINES).forEach(e -> {
            if (!s.isEmpty()) s.append('.');
            s.append(e.getKey()).append(':').append(e.getValue());
        });
        response.addHeader(HttpHeaders.SET_COOKIE,
                cookie(CART_COOKIE, s.toString(), s.isEmpty() ? Duration.ZERO : Duration.ofDays(30)).toString());
    }

    private ResponseCookie cookie(String name, String value, Duration maxAge) {
        return ResponseCookie.from(name, value).path("/gift-shop").httpOnly(true).secure(secureCookies)
                .sameSite("Lax").maxAge(maxAge).build();
    }

    private static String cookieValue(HttpServletRequest request, String name) {
        if (request.getCookies() == null) return null;
        for (Cookie c : request.getCookies()) if (name.equals(c.getName())) return c.getValue();
        return null;
    }

    private static String notFound(HttpServletResponse response) {
        response.setStatus(HttpStatus.NOT_FOUND.value());
        return "site/not-found";
    }

    private static String clean(String s, int max) {
        if (s == null || s.isBlank()) return null;
        String t = s.strip().replaceAll("\\s+", " ");
        return t.length() > max ? t.substring(0, max) : t;
    }
}
