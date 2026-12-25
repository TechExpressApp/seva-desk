package com.sevadesk.payments;

import com.sevadesk.platform.TenantContext;
import com.stripe.StripeClient;
import com.stripe.exception.StripeException;
import com.stripe.param.CouponCreateParams;
import com.stripe.param.RefundCreateParams;
import com.stripe.param.checkout.SessionCreateParams;
import com.stripe.param.checkout.SessionCreateParams.LineItem.PriceData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Locale;

/**
 * Starts a Stripe Checkout payment for something other than a donation (e.g. a gift shop order), on the temple's
 * own Stripe account. When it is paid, the webhook publishes {@link CheckoutPaid} with the same kind and reference.
 */
@Service
public class OrderCheckout {

    private static final Logger log = LoggerFactory.getLogger(OrderCheckout.class);

    public record Line(String name, BigDecimal unitPrice, int quantity) {}

    /**
     * @param kind      who handles the payment when it arrives, e.g. "shop"
     * @param reference that module's own id for the order
     * @param discount  amount taken off the whole payment (0 for none), shown on Stripe's page as discountLabel
     */
    public record Payment(String kind, String reference, String description, List<Line> lines, BigDecimal discount,
                          String discountLabel, String email, String successUrl, String cancelUrl) {}

    public record Started(String sessionId, String url) {}

    private final StripeAccounts accounts;

    OrderCheckout(StripeAccounts accounts) {
        this.accounts = accounts;
    }

    public boolean enabled() {
        return accounts.current().isPresent();
    }

    public boolean testMode() {
        return accounts.current().map(StripeAccounts.Account::testMode).orElse(false);
    }

    /**
     * Refunds part or all of a payment made through {@link #start}. @return Stripe's refund id
     * @throws GiftCheckout.PaymentsUnavailable with Stripe's reason if the refund is refused
     */
    public String refund(String paymentIntent, BigDecimal amount) {
        var account = accounts.current()
                .orElseThrow(() -> new GiftCheckout.PaymentsUnavailable("Online payments are not set up"));
        try {
            var refund = new StripeClient(account.secretKey()).v1().refunds().create(RefundCreateParams.builder()
                    .setPaymentIntent(paymentIntent).setAmount(cents(amount)).build());
            log.info("Refunded {} of {} ({})", amount, paymentIntent, refund.getId());
            return refund.getId();
        } catch (StripeException e) {
            log.warn("Stripe refund of {} failed: {}", paymentIntent, e.getMessage());
            String reason = e.getStripeError() != null && e.getStripeError().getMessage() != null
                    ? e.getStripeError().getMessage() : e.getMessage();
            throw new GiftCheckout.PaymentsUnavailable("Stripe did not make the refund: " + reason);
        }
    }

    public Started start(Payment p) {
        var account = accounts.current()
                .orElseThrow(() -> new GiftCheckout.PaymentsUnavailable("Online payments are not set up yet"));
        var tenant = TenantContext.require();
        String currency = tenant.currency().toLowerCase(Locale.ROOT);
        var client = new StripeClient(account.secretKey());

        var params = SessionCreateParams.builder()
                .setMode(SessionCreateParams.Mode.PAYMENT)
                .setSuccessUrl(p.successUrl())
                .setCancelUrl(p.cancelUrl())
                .setClientReferenceId(tenant.slug())
                .putMetadata("tenant", tenant.slug()).putMetadata("kind", p.kind()).putMetadata("reference", p.reference())
                .setPaymentIntentData(SessionCreateParams.PaymentIntentData.builder()
                        .setDescription(p.description())
                        .putMetadata("tenant", tenant.slug()).putMetadata("kind", p.kind())
                        .putMetadata("reference", p.reference())
                        .build());
        if (p.email() != null && !p.email().isBlank()) params.setCustomerEmail(p.email().trim());
        for (Line line : p.lines()) {
            params.addLineItem(SessionCreateParams.LineItem.builder()
                    .setQuantity((long) line.quantity())
                    .setPriceData(PriceData.builder().setCurrency(currency).setUnitAmount(cents(line.unitPrice()))
                            .setProductData(PriceData.ProductData.builder().setName(line.name()).build())
                            .build())
                    .build());
        }

        try {
            if (p.discount() != null && p.discount().signum() > 0) {
                // A one-off Stripe coupon for exactly this discount, so Stripe's page and receipt show it.
                var coupon = client.v1().coupons().create(CouponCreateParams.builder()
                        .setAmountOff(cents(p.discount())).setCurrency(currency)
                        .setDuration(CouponCreateParams.Duration.ONCE).setMaxRedemptions(1L)
                        .setName(p.discountLabel() == null ? "Discount" : p.discountLabel())
                        .build());
                params.addDiscount(SessionCreateParams.Discount.builder().setCoupon(coupon.getId()).build());
            }
            var session = client.v1().checkout().sessions().create(params.build());
            log.info("Started Stripe checkout {} for {} {} ({})", session.getId(), p.kind(), p.reference(), tenant.slug());
            return new Started(session.getId(), session.getUrl());
        } catch (StripeException e) {
            log.warn("Stripe checkout failed for {} {}: {}", p.kind(), tenant.slug(), e.getMessage());
            String message = "The payment page could not be opened. Please try again in a moment.";
            if (account.testMode()) {
                String reason = e.getStripeError() != null && e.getStripeError().getMessage() != null
                        ? e.getStripeError().getMessage() : e.getMessage();
                message += " (Test mode – Stripe said: " + reason + ")";
            }
            throw new GiftCheckout.PaymentsUnavailable(message);
        }
    }

    private static long cents(BigDecimal amount) {
        return amount.movePointRight(2).setScale(0, RoundingMode.HALF_UP).longValueExact();
    }
}
