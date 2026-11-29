package com.sevadesk.payments;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Published (synchronously, inside the webhook request) when a payment started with {@link OrderCheckout} is paid.
 * Listeners must be idempotent: Stripe may deliver the same event more than once. If a listener throws, the webhook
 * answers 500 and Stripe retries later.
 *
 * @param kind      e.g. "shop"
 * @param reference the id the module gave when starting the payment
 */
public record CheckoutPaid(String kind, String reference, String sessionId, String paymentReference,
                           BigDecimal amount, Instant paidAt) {}
