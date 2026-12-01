package com.sevadesk.shop;

import com.sevadesk.platform.TenantScopedEntity;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** A shop order. It exists from the moment the customer goes to pay; Stripe's webhook marks it PAID. */
@Entity
@Table(name = "shop_order")
public class ShopOrder extends TenantScopedEntity {

    public enum Delivery {
        PICKUP("Pickup at the temple"), SHIP("Ship to home");

        private final String label;
        Delivery(String label) { this.label = label; }
        public String label() { return label; }
    }

    public enum Status {
        PENDING_PAYMENT("Waiting for payment"),
        PAID("Paid – being prepared"),
        PROCESSING("Being prepared"),
        READY_FOR_PICKUP("Ready for pickup at the temple"),
        SHIPPED("Shipped"),
        COMPLETED("Completed"),
        CANCELLED("Cancelled");

        private final String label;
        Status(String label) { this.label = label; }
        public String label() { return label; }

        /** Paid and not cancelled: the items are reserved for the customer. */
        public boolean holdsStock() {
            return this != PENDING_PAYMENT && this != CANCELLED;
        }
    }

    @Column(name = "order_number") private String orderNumber;
    @Column(name = "access_key") private String accessKey;
    @Enumerated(EnumType.STRING) private Status status = Status.PENDING_PAYMENT;
    @Column(name = "customer_name") private String customerName;
    @Column(name = "customer_email") private String customerEmail;
    @Column(name = "customer_phone") private String customerPhone;
    @Column(name = "contact_id") private UUID contactId;
    @Enumerated(EnumType.STRING) private Delivery delivery;
    @Column(name = "ship_line1") private String shipLine1;
    @Column(name = "ship_line2") private String shipLine2;
    @Column(name = "ship_city") private String shipCity;
    @Column(name = "ship_state") private String shipState;
    @Column(name = "ship_zip") private String shipZip;
    @Column(name = "coupon_code") private String couponCode;
    @Column(name = "coupon_percent") private Integer couponPercent;
    private BigDecimal subtotal;
    private BigDecimal discount;
    private BigDecimal shipping;
    private BigDecimal total;
    @Column(name = "stripe_session_id") private String stripeSessionId;
    @Column(name = "payment_reference") private String paymentReference;
    @Column(name = "paid_at") private Instant paidAt;
    @Column(name = "stock_restored") private boolean stockRestored;
    @Column(name = "tracking_number") private String trackingNumber;
    @Column(name = "staff_note") private String staffNote;
    @Column(name = "base_url") private String baseUrl;
    /** Set for orders with Maha Prasad: the Sunday they are collected at the temple. */
    @Column(name = "pickup_date") private java.time.LocalDate pickupDate;

    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("productName")
    private List<OrderItem> items = new ArrayList<>();

    protected ShopOrder() {}

    ShopOrder(String orderNumber, String accessKey, String baseUrl) {
        this.orderNumber = orderNumber;
        this.accessKey = accessKey;
        this.baseUrl = baseUrl;
    }

    void addItem(OrderItem item) {
        item.setOrder(this);
        items.add(item);
    }

    public String getOrderNumber() { return orderNumber; }
    String getAccessKey() { return accessKey; }
    public Status getStatus() { return status; }
    void setStatus(Status v) { status = v; }
    public String getCustomerName() { return customerName; }
    public String getCustomerEmail() { return customerEmail; }
    public String getCustomerPhone() { return customerPhone; }
    void setCustomer(String name, String email, String phone) {
        customerName = name;
        customerEmail = email;
        customerPhone = phone;
    }
    public UUID getContactId() { return contactId; }
    void setContactId(UUID v) { contactId = v; }
    public Delivery getDelivery() { return delivery; }
    void setDelivery(Delivery v) { delivery = v; }
    public String getShipLine1() { return shipLine1; }
    public String getShipLine2() { return shipLine2; }
    public String getShipCity() { return shipCity; }
    public String getShipState() { return shipState; }
    public String getShipZip() { return shipZip; }
    void setShipTo(String line1, String line2, String city, String state, String zip) {
        shipLine1 = line1;
        shipLine2 = line2;
        shipCity = city;
        shipState = state;
        shipZip = zip;
    }
    public String getCouponCode() { return couponCode; }
    public Integer getCouponPercent() { return couponPercent; }
    void setCoupon(String code, Integer percent) {
        couponCode = code;
        couponPercent = percent;
    }
    public BigDecimal getSubtotal() { return subtotal; }
    public BigDecimal getDiscount() { return discount; }
    public BigDecimal getShipping() { return shipping; }
    public BigDecimal getTotal() { return total; }
    void setAmounts(BigDecimal subtotal, BigDecimal discount, BigDecimal shipping, BigDecimal total) {
        this.subtotal = subtotal;
        this.discount = discount;
        this.shipping = shipping;
        this.total = total;
    }
    String getStripeSessionId() { return stripeSessionId; }
    void setStripeSessionId(String v) { stripeSessionId = v; }
    public String getPaymentReference() { return paymentReference; }
    public Instant getPaidAt() { return paidAt; }
    void markPaid(String reference, Instant when) {
        paymentReference = reference;
        paidAt = when;
        status = Status.PAID;
    }
    boolean isStockRestored() { return stockRestored; }
    void stockRestored() { stockRestored = true; }
    public String getTrackingNumber() { return trackingNumber; }
    void setTrackingNumber(String v) { trackingNumber = v; }
    public String getStaffNote() { return staffNote; }
    void setStaffNote(String v) { staffNote = v; }
    String getBaseUrl() { return baseUrl; }
    public java.time.LocalDate getPickupDate() { return pickupDate; }
    void setPickupDate(java.time.LocalDate v) { pickupDate = v; }

    /** "Sunday, December 6, from 6:30 PM at the Sunday feast" for Maha Prasad orders, else null. */
    public String pickupDescription() {
        return pickupDate == null ? null : PrasadPickup.describe(pickupDate);
    }

    /** How the order reaches the customer, e.g. "Pickup on Sunday, December 6, from 6:30 PM at the Sunday feast". */
    public String deliveryLabel() {
        if (pickupDate != null) return "Pickup on " + PrasadPickup.describe(pickupDate);
        return delivery.label();
    }
    public List<OrderItem> getItems() { return items; }

    /** One line for lists and emails, e.g. "Bhagavad-gita As It Is × 2, Japa beads × 1". */
    public String itemSummary() {
        return String.join(", ", items.stream().map(i -> i.getProductName() + " × " + i.getQuantity()).toList());
    }

    public String shippingAddress() {
        if (delivery != Delivery.SHIP) return null;
        StringBuilder s = new StringBuilder(shipLine1);
        if (shipLine2 != null && !shipLine2.isBlank()) s.append(", ").append(shipLine2);
        s.append(", ").append(shipCity).append(", ").append(shipState).append(' ').append(shipZip);
        return s.toString();
    }
}
