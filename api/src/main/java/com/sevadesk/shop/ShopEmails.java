package com.sevadesk.shop;

import com.sevadesk.platform.AppUser;
import com.sevadesk.platform.AppUserRepository;
import com.sevadesk.platform.Mailer;
import com.sevadesk.platform.PlatformUsers;
import com.sevadesk.platform.Role;
import com.sevadesk.platform.TenantContext;
import com.sevadesk.platform.TenantRepository;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.Currency;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/** Plain-text emails for the shop. A mail problem never undoes an order; it is logged by the Mailer. */
@Component
class ShopEmails {

    private final Mailer mailer;
    private final TenantRepository tenants;
    private final AppUserRepository users;

    private final PlatformUsers platform;

    ShopEmails(Mailer mailer, TenantRepository tenants, AppUserRepository users, PlatformUsers platform) {
        this.platform = platform;
        this.mailer = mailer;
        this.tenants = tenants;
        this.users = users;
    }

    void orderConfirmed(ShopOrder o) {
        String temple = templeName();
        String next = o.getPickupDate() != null
                ? "Please collect your order at the temple on " + PrasadPickup.describe(o.getPickupDate())
                  + ", and mention order " + o.getOrderNumber() + "."
                : o.getDelivery() == ShopOrder.Delivery.PICKUP
                ? "We'll email you when your order is ready to collect at the temple."
                : "We'll email you when your order ships.";
        mailer.send(o.getCustomerEmail(), "Your order " + o.getOrderNumber() + " – " + temple, """
                Hare Krishna, %s!

                Thank you for your order from the %s shop. Your payment was received.

                Order %s
                %s
                %s
                %s

                %s
                See your order any time: %s/gift-shop/account

                -- %s
                """.formatted(firstName(o), temple, o.getOrderNumber(), lines(o), totals(o), delivery(o), next,
                o.getBaseUrl(), temple));
    }

    void newOrderForTemple(ShopOrder o) {
        var tenant = tenants.findById(TenantContext.require().id()).orElseThrow();
        Set<String> recipients = new LinkedHashSet<>();
        String notify = tenant.getNotificationEmail();
        if (notify != null && !notify.isBlank() && !platform.is(notify)) recipients.add(notify.strip().toLowerCase());
        recipients.addAll(shopStaffEmails());
        if (recipients.isEmpty()) return;
        String subject = (o.getPickupDate() != null ? "New Maha Prasad order " : "New shop order ")
                + o.getOrderNumber() + " – " + o.getCustomerName();
        String body = """
                A new shop order was paid.

                Order %s
                Customer: %s, %s, %s
                %s
                %s
                %s
                %s
                Manage it in SevaDesk: %s/app/admin/shop-orders

                -- SevaDesk, %s
                """.formatted(o.getOrderNumber(), o.getCustomerName(), o.getCustomerEmail(), o.getCustomerPhone(),
                lines(o), totals(o), delivery(o), o.getStaffNote() == null ? "" : "Note: " + o.getStaffNote() + "\n",
                o.getBaseUrl(), tenant.getName());
        for (String to : recipients) mailer.send(to, subject, body);
    }

    /** Active staff whose roles open the shop module (administrators and the gift shop role). */
    private Set<String> shopStaffEmails() {
        Set<String> emails = new LinkedHashSet<>();
        for (AppUser u : users.findAll()) {
            if (!u.isActive() || u.getEmail() == null || u.getEmail().isBlank()) continue;
            if (platform.is(u)) continue;                       // the SevaDesk provider's login: no order emails
            boolean shop = u.getRoles().stream()
                    .filter(Role::isValid)
                    .anyMatch(r -> Role.valueOf(r).modules().contains("shop"));
            if (shop) emails.add(u.getEmail().strip().toLowerCase());
        }
        return emails;
    }

    void statusChanged(ShopOrder o) {
        String temple = templeName();
        String what = switch (o.getStatus()) {
            case READY_FOR_PICKUP -> "Your order is ready to collect at the temple. Please mention order "
                    + o.getOrderNumber() + " when you pick it up.";
            case SHIPPED -> "Your order is on its way." + (o.getTrackingNumber() == null ? ""
                    : "\nTracking number: " + o.getTrackingNumber());
            case COMPLETED -> "Your order is complete. Thank you!";
            case CANCELLED -> "Your order has been cancelled. If you were charged, the temple will arrange your "
                    + "refund; please contact us with any questions.";
            default -> "Your order status is now: " + o.getStatus().label() + ".";
        };
        mailer.send(o.getCustomerEmail(), "Order " + o.getOrderNumber() + ": " + o.getStatus().label() + " – " + temple, """
                Hare Krishna, %s!

                %s

                Order %s
                %s

                See your order any time: %s/gift-shop/account

                -- %s
                """.formatted(firstName(o), what, o.getOrderNumber(), lines(o), o.getBaseUrl(), temple));
    }

    void signInLink(String email, String link) {
        String temple = templeName();
        mailer.send(email, "Sign in to see your orders – " + temple, """
                Hare Krishna!

                Use this link to see your %s shop orders. It works once, within %d minutes:

                %s

                If you didn't ask for this, you can ignore this email.

                -- %s
                """.formatted(temple, Shop.LOGIN_LINK_VALID.toMinutes(), link, temple));
    }

    private String templeName() {
        return tenants.findById(TenantContext.require().id()).map(t -> t.getName()).orElse("the temple");
    }

    private static String firstName(ShopOrder o) {
        String n = o.getCustomerName().strip();
        int space = n.indexOf(' ');
        return space > 0 ? n.substring(0, space) : n;
    }

    private static String lines(ShopOrder o) {
        StringBuilder s = new StringBuilder();
        for (OrderItem i : o.getItems()) {
            s.append("  ").append(i.getQuantity()).append(" × ").append(i.getProductName())
                    .append("  ").append(money(i.getLineTotal())).append('\n');
        }
        return s.toString().stripTrailing();
    }

    private static String totals(ShopOrder o) {
        StringBuilder s = new StringBuilder("Items: ").append(money(o.getSubtotal()));
        if (o.getDiscount().signum() > 0) {
            s.append("\nCoupon ").append(o.getCouponCode()).append(": -").append(money(o.getDiscount()));
        }
        if (o.getDelivery() == ShopOrder.Delivery.SHIP) s.append("\nShipping: ").append(money(o.getShipping()));
        return s.append("\nTotal paid: ").append(money(o.getTotal())).toString();
    }

    private static String delivery(ShopOrder o) {
        if (o.getPickupDate() != null) return "Pickup: " + PrasadPickup.describe(o.getPickupDate());
        return o.getDelivery() == ShopOrder.Delivery.PICKUP ? "Delivery: pickup at the temple"
                : "Delivery: ship to " + o.shippingAddress();
    }

    static String money(BigDecimal amount) {
        var f = NumberFormat.getCurrencyInstance(Locale.US);
        f.setCurrency(Currency.getInstance(TenantContext.require().currency()));
        return f.format(amount);
    }
}
