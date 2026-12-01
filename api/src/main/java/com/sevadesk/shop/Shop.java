package com.sevadesk.shop;

import com.sevadesk.contacts.ContactMatcher;
import com.sevadesk.contacts.ContactMatcher.DonorDetails;
import com.sevadesk.payments.CheckoutPaid;
import com.sevadesk.payments.OrderCheckout;
import com.sevadesk.platform.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The shop as the public website sees it: products, pricing a cart, placing an order and paying through the
 * temple's Stripe account, and customers' own orders. Staff manage everything through {@link ShopAdminController}.
 */
@Service
public class Shop {

    private static final Logger log = LoggerFactory.getLogger(Shop.class);
    static final String KIND = "shop";
    public static final int MAX_QTY_PER_LINE = 20;
    static final Duration LOGIN_LINK_VALID = Duration.ofMinutes(30);
    static final int MAX_LOGIN_LINKS_PER_HOUR = 3;
    private static final SecureRandom RANDOM = new SecureRandom();

    public record CartLine(UUID productId, int quantity) {}

    public record QuoteLine(Product product, int quantity, BigDecimal lineTotal, BigDecimal lineShipping) {}

    /**
     * What the cart costs. problems lists anything that stops checkout (out of stock, unavailable); couponProblem
     * explains a coupon code that can't be used (the quote is then without a discount).
     */
    public record Quote(List<QuoteLine> lines, ShopOrder.Delivery delivery, BigDecimal subtotal, BigDecimal discount,
                        BigDecimal shipping, BigDecimal total, String couponCode, Integer couponPercent,
                        String couponProblem, List<String> problems, LocalDate pickupDate) {
        public boolean isEmpty() { return lines.isEmpty(); }
        public int itemCount() { return lines.stream().mapToInt(QuoteLine::quantity).sum(); }
        public boolean canCheckout() { return !lines.isEmpty() && problems.isEmpty(); }
        /** The cart has Maha Prasad: the whole order is picked up on pickupDate. */
        public boolean hasPrasad() { return pickupDate != null; }
        public String pickupDescription() { return pickupDate == null ? null : PrasadPickup.describe(pickupDate); }
    }

    public record Customer(String name, String email, String phone) {}

    public record ShipTo(String line1, String line2, String city, String state, String zip) {}

    public record Photo(String contentType, byte[] data) {}

    /** Something the customer has to fix before paying; the message is shown on the page. */
    public static class ShopProblem extends RuntimeException {
        public ShopProblem(String message) { super(message); }
    }

    private final ProductRepository products;
    private final ProductPhotoRepository photos;
    private final CouponRepository coupons;
    private final ShopOrderRepository orders;
    private final LoginTokenRepository loginTokens;
    private final ContactMatcher contacts;
    private final OrderCheckout checkout;
    private final ShopEmails emails;

    Shop(ProductRepository products, ProductPhotoRepository photos, CouponRepository coupons,
         ShopOrderRepository orders, LoginTokenRepository loginTokens, ContactMatcher contacts,
         OrderCheckout checkout, ShopEmails emails) {
        this.products = products;
        this.photos = photos;
        this.coupons = coupons;
        this.orders = orders;
        this.loginTokens = loginTokens;
        this.contacts = contacts;
        this.checkout = checkout;
        this.emails = emails;
    }

    // ---- catalogue -------------------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public List<Product> catalogue(Product.Category category) {
        return products.findByActiveTrueAndCategoryOrderBySortOrderAscNameAsc(category);
    }

    /** The Sunday a Maha Prasad order placed now is collected on. */
    public LocalDate nextPrasadPickup() {
        return PrasadPickup.sundayFor(java.time.ZonedDateTime.now(TenantContext.require().zone()));
    }

    @Transactional(readOnly = true)
    public Optional<Photo> photo(UUID productId) {
        return photos.findById(productId).map(p -> new Photo(p.getContentType(), p.getData()));
    }

    public boolean paymentsEnabled() {
        return checkout.enabled();
    }

    public boolean testMode() {
        return checkout.testMode();
    }

    // ---- pricing ---------------------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public Quote quote(List<CartLine> cart, ShopOrder.Delivery delivery, String couponCode) {
        return price(cart, delivery, couponCode, false);
    }

    private Quote price(List<CartLine> cart, ShopOrder.Delivery delivery, String couponCode, boolean lock) {
        if (delivery == null) delivery = ShopOrder.Delivery.PICKUP;
        Map<UUID, Integer> wanted = new LinkedHashMap<>();
        for (CartLine l : cart) {
            if (l.productId() != null && l.quantity() > 0) wanted.merge(l.productId(), l.quantity(), Integer::sum);
        }
        Map<UUID, Product> found = (lock ? products.lockAll(wanted.keySet()) : products.findAllById(wanted.keySet()))
                .stream().collect(Collectors.toMap(Product::getId, Function.identity()));

        List<QuoteLine> lines = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        BigDecimal subtotal = BigDecimal.ZERO;
        BigDecimal shipping = BigDecimal.ZERO;
        for (var e : wanted.entrySet()) {
            Product p = found.get(e.getKey());
            if (p == null || !p.isActive()) continue;                       // removed from the shop: drop quietly
            int qty = Math.min(e.getValue(), MAX_QTY_PER_LINE);
            if (p.getStockQty() <= 0) problems.add(p.getName() + " is out of stock. Please remove it to continue.");
            else if (qty > p.getStockQty()) problems.add("Only " + p.getStockQty() + " of " + p.getName()
                    + " left. Please lower the quantity to continue.");
            BigDecimal line = p.getPrice().multiply(BigDecimal.valueOf(qty));
            BigDecimal lineShipping = p.getShippingCost().multiply(BigDecimal.valueOf(qty));
            lines.add(new QuoteLine(p, qty, line, lineShipping));
            subtotal = subtotal.add(line);
            shipping = shipping.add(lineShipping);
        }
        // Maha Prasad is only picked up at the temple, so an order with any of it is a Sunday pickup order
        LocalDate pickupDate = null;
        if (lines.stream().anyMatch(l -> l.product().isPrasad())) {
            delivery = ShopOrder.Delivery.PICKUP;
            pickupDate = nextPrasadPickup();
        }
        if (delivery == ShopOrder.Delivery.PICKUP) shipping = BigDecimal.ZERO;

        String code = blankToNull(couponCode);
        Integer percent = null;
        String couponProblem = null;
        BigDecimal discount = BigDecimal.ZERO;
        if (code != null) {
            var coupon = coupons.findByCode(code.strip());
            if (coupon.isEmpty()) couponProblem = "We couldn't find that coupon code.";
            else {
                couponProblem = coupon.get().problemOn(LocalDate.now(TenantContext.require().zone()));
                if (couponProblem == null) {
                    code = coupon.get().getCode();
                    percent = coupon.get().getPercentOff();
                    discount = subtotal.multiply(BigDecimal.valueOf(percent)).movePointLeft(2)
                            .setScale(2, RoundingMode.HALF_UP);
                }
            }
            if (couponProblem != null) code = code.strip().toUpperCase(Locale.ROOT);
        }
        BigDecimal total = subtotal.subtract(discount).add(shipping).setScale(2, RoundingMode.HALF_UP);
        return new Quote(lines, delivery, subtotal.setScale(2, RoundingMode.HALF_UP), discount,
                shipping.setScale(2, RoundingMode.HALF_UP), total, code, percent, couponProblem, problems, pickupDate);
    }

    // ---- ordering --------------------------------------------------------------------------------------------

    /**
     * Saves the order (waiting for payment) and opens Stripe Checkout for it.
     * @return the Stripe page to send the customer to
     */
    @Transactional
    public String placeOrder(List<CartLine> cart, ShopOrder.Delivery delivery, String couponCode, Customer customer,
                             ShipTo shipTo, String baseUrl) {
        if (!checkout.enabled()) throw new ShopProblem("Online payment is not available yet. Please try again later.");
        Quote q = price(cart, delivery, couponCode, false);
        if (q.isEmpty()) throw new ShopProblem("Your cart is empty.");
        if (!q.problems().isEmpty()) throw new ShopProblem(q.problems().getFirst());
        if (q.couponProblem() != null) throw new ShopProblem(q.couponProblem());
        if (q.total().signum() <= 0) throw new ShopProblem("This order has nothing to pay. Please contact the temple.");

        var order = new ShopOrder("GS-" + orders.nextNumber(), randomToken(), baseUrl);
        order.setCustomer(customer.name(), customer.email().toLowerCase(Locale.ROOT), customer.phone());
        order.setDelivery(q.delivery());
        order.setPickupDate(q.pickupDate());
        if (q.delivery() == ShopOrder.Delivery.SHIP) {
            order.setShipTo(shipTo.line1(), blankToNull(shipTo.line2()), shipTo.city(), shipTo.state(), shipTo.zip());
        }
        order.setCoupon(q.couponCode(), q.couponPercent());
        order.setAmounts(q.subtotal(), q.discount(), q.shipping(), q.total());
        for (QuoteLine l : q.lines()) {
            order.addItem(new OrderItem(l.product().getId(), l.product().getName(), l.product().getPrice(),
                    q.delivery() == ShopOrder.Delivery.SHIP ? l.product().getShippingCost() : BigDecimal.ZERO,
                    l.quantity()));
        }
        contacts.findOrCreate(DonorDetails.fromFullName(customer.name(), customer.email(), customer.phone()),
                "Gift shop order").ifPresent(m -> order.setContactId(m.contact().getId()));
        orders.save(order);

        List<OrderCheckout.Line> lines = new ArrayList<>();
        for (QuoteLine l : q.lines()) lines.add(new OrderCheckout.Line(l.product().getName(), l.product().getPrice(), l.quantity()));
        if (q.shipping().signum() > 0) lines.add(new OrderCheckout.Line("Shipping", q.shipping(), 1));
        var started = checkout.start(new OrderCheckout.Payment(KIND, order.getId().toString(),
                "Shop order " + order.getOrderNumber(), lines, q.discount(),
                q.couponCode() == null ? null : "Coupon " + q.couponCode() + " (" + q.couponPercent() + "% off)",
                order.getCustomerEmail(),
                baseUrl + "/gift-shop/thank-you?order=" + order.getOrderNumber() + "&key=" + order.getAccessKey(),
                baseUrl + "/gift-shop/cart?cancelled"));
        order.setStripeSessionId(started.sessionId());
        log.info("Gift shop order {} waiting for payment ({} items, {})", order.getOrderNumber(), q.itemCount(), q.total());
        return started.url();
    }

    /** Stripe's webhook: the order is paid. Takes the items out of stock and emails the customer and the temple. */
    @EventListener
    @Transactional
    public void onPaid(CheckoutPaid paid) {
        if (!KIND.equals(paid.kind())) return;
        UUID id;
        try {
            id = UUID.fromString(paid.reference());
        } catch (IllegalArgumentException e) {
            log.warn("Stripe payment for an unknown gift shop order reference '{}'", paid.reference());
            return;
        }
        var order = orders.findById(id).orElse(null);
        if (order == null) {
            log.warn("Stripe payment for gift shop order {} that doesn't exist", id);
            return;
        }
        if (order.getStatus() != ShopOrder.Status.PENDING_PAYMENT) return;     // already recorded (repeat delivery)

        var locked = products.lockAll(order.getItems().stream().map(OrderItem::getProductId)
                        .filter(java.util.Objects::nonNull).toList())
                .stream().collect(Collectors.toMap(Product::getId, Function.identity()));
        List<String> short_ = new ArrayList<>();
        for (OrderItem item : order.getItems()) {
            Product p = item.getProductId() == null ? null : locked.get(item.getProductId());
            if (p == null) continue;
            if (p.getStockQty() < item.getQuantity()) short_.add(item.getProductName());
            p.takeFromStock(item.getQuantity());
        }
        if (order.getCouponCode() != null) coupons.findByCode(order.getCouponCode()).ifPresent(Coupon::used);
        order.markPaid(paid.paymentReference(), paid.paidAt());
        List<String> notes = new ArrayList<>();
        if (!short_.isEmpty()) notes.add("Not enough stock when paid for: " + String.join(", ", short_) + ".");
        if (paid.amount() != null && paid.amount().compareTo(order.getTotal()) != 0) {
            notes.add("Stripe amount " + paid.amount() + " differs from the order total " + order.getTotal() + ".");
        }
        if (!notes.isEmpty()) order.setStaffNote(String.join(" ", notes));
        log.info("Gift shop order {} paid", order.getOrderNumber());
        afterCommit(() -> {
            emails.orderConfirmed(order);
            emails.newOrderForTemple(order);
        });
    }

    // ---- the customer's own orders ---------------------------------------------------------------------------

    /** The thank-you page right after paying: the order's private key stands in for signing in. */
    @Transactional(readOnly = true)
    public Optional<ShopOrder> orderWithKey(String orderNumber, String key) {
        if (orderNumber == null || key == null) return Optional.empty();
        return orders.findByOrderNumber(orderNumber)
                .filter(o -> MessageDigest.isEqual(o.getAccessKey().getBytes(StandardCharsets.UTF_8),
                        key.getBytes(StandardCharsets.UTF_8)))
                .map(Shop::loaded);
    }

    @Transactional(readOnly = true)
    public List<ShopOrder> ordersFor(String email) {
        return orders.findForCustomer(email).stream().map(Shop::loaded).toList();
    }

    @Transactional(readOnly = true)
    public Optional<ShopOrder> orderFor(String email, String orderNumber) {
        return orders.findByOrderNumber(orderNumber)
                .filter(o -> o.getStatus() != ShopOrder.Status.PENDING_PAYMENT)
                .filter(o -> o.getCustomerEmail().equalsIgnoreCase(email))
                .map(Shop::loaded);
    }

    /**
     * Emails a one-time sign-in link if this email has orders. Silent otherwise (and when asked too often), so the
     * page never reveals who has bought from the shop.
     */
    @Transactional
    public void sendSignInLink(String email, String baseUrl) {
        if (email == null || email.isBlank()) return;
        String e = email.strip().toLowerCase(Locale.ROOT);
        if (orders.findForCustomer(e).isEmpty()) return;
        if (loginTokens.countRecent(e, Instant.now().minus(Duration.ofHours(1))) >= MAX_LOGIN_LINKS_PER_HOUR) {
            log.warn("Too many gift shop sign-in links requested for one email at {}", TenantContext.require().slug());
            return;
        }
        String token = randomToken();
        loginTokens.save(new LoginToken(e, sha256(token), Instant.now().plus(LOGIN_LINK_VALID)));
        afterCommit(() -> emails.signInLink(e, baseUrl + "/gift-shop/account/verify?token=" + token));
    }

    /** @return the email the link was sent to, if the link is valid; it can be used only once */
    @Transactional
    public Optional<String> useSignInLink(String token) {
        if (token == null || token.isBlank()) return Optional.empty();
        var t = loginTokens.findByTokenHash(sha256(token.strip())).filter(LoginToken::usable);
        t.ifPresent(LoginToken::markUsed);
        return t.map(LoginToken::getEmail);
    }

    // ---- helpers ---------------------------------------------------------------------------------------------

    private static ShopOrder loaded(ShopOrder o) {
        o.getItems().size();     // load the items while the transaction is open
        return o;
    }

    static void afterCommit(Runnable work) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    work.run();
                }
            });
        } else {
            work.run();
        }
    }

    static String randomToken() {
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
