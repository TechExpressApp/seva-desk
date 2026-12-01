package com.sevadesk.shop;

import com.sevadesk.platform.TenantContext;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/** Admin API for the gift shop: products (with photos and stock), coupon codes and orders. */
@RestController
@RequestMapping("/api/shop")
@PreAuthorize("hasAnyRole('ADMIN','GIFT_SHOP')")
class ShopAdminController {

    private static final Logger log = LoggerFactory.getLogger(ShopAdminController.class);
    static final int MAX_PHOTO_BYTES = 3 * 1024 * 1024;

    // ---- products --------------------------------------------------------------------------------------------

    record ProductForm(@NotBlank @Size(max = 200) String name, @Size(max = 5000) String description,
                       @NotNull @DecimalMin("0.00") @DecimalMax("100000.00") BigDecimal price,
                       @NotNull @DecimalMin("0.00") @DecimalMax("10000.00") BigDecimal shippingCost,
                       @Min(0) @Max(1000000) int stockQty, boolean active, @Min(0) @Max(100000) int sortOrder,
                       Product.Category category) {}

    record ProductView(UUID id, String name, String description, BigDecimal price, BigDecimal shippingCost,
                       int stockQty, boolean active, int sortOrder, String photoUrl, Instant updatedAt,
                       Product.Category category) {
        static ProductView of(Product p) {
            return new ProductView(p.getId(), p.getName(), p.getDescription(), p.getPrice(), p.getShippingCost(),
                    p.getStockQty(), p.isActive(), p.getSortOrder(), p.getPhotoUrl(), p.getUpdatedAt(), p.getCategory());
        }
    }

    // ---- coupons ---------------------------------------------------------------------------------------------

    record CouponForm(@NotBlank @Size(max = 40) @Pattern(regexp = "[A-Za-z0-9_-]+",
                              message = "Use only letters, numbers, - and _") String code,
                      @Min(1) @Max(100) int percentOff, boolean active, LocalDate expiresOn,
                      @Min(1) Integer maxUses) {}

    record CouponView(UUID id, String code, int percentOff, boolean active, LocalDate expiresOn, Integer maxUses,
                      int timesUsed) {
        static CouponView of(Coupon c) {
            return new CouponView(c.getId(), c.getCode(), c.getPercentOff(), c.isActive(), c.getExpiresOn(),
                    c.getMaxUses(), c.getTimesUsed());
        }
    }

    // ---- orders ----------------------------------------------------------------------------------------------

    record ItemView(String productName, BigDecimal unitPrice, BigDecimal unitShipping, int quantity, BigDecimal lineTotal) {}

    record OrderView(UUID id, String orderNumber, ShopOrder.Status status, String statusLabel, Instant createdAt,
                     Instant paidAt, String customerName, String customerEmail, String customerPhone, UUID contactId,
                     ShopOrder.Delivery delivery, String shippingAddress, String couponCode, Integer couponPercent,
                     BigDecimal subtotal, BigDecimal discount, BigDecimal shipping, BigDecimal total,
                     String paymentReference, String trackingNumber, String staffNote, String itemSummary,
                     List<ItemView> items, LocalDate pickupDate) {
        static OrderView of(ShopOrder o) {
            return new OrderView(o.getId(), o.getOrderNumber(), o.getStatus(), o.getStatus().label(), o.getCreatedAt(),
                    o.getPaidAt(), o.getCustomerName(), o.getCustomerEmail(), o.getCustomerPhone(), o.getContactId(),
                    o.getDelivery(), o.shippingAddress(), o.getCouponCode(), o.getCouponPercent(), o.getSubtotal(),
                    o.getDiscount(), o.getShipping(), o.getTotal(), o.getPaymentReference(), o.getTrackingNumber(),
                    o.getStaffNote(), o.itemSummary(),
                    o.getItems().stream().map(i -> new ItemView(i.getProductName(), i.getUnitPrice(),
                            i.getUnitShipping(), i.getQuantity(), i.getLineTotal())).toList(), o.getPickupDate());
        }
    }

    /** One Sunday's Maha Prasad: how much of each item to prepare, and who collects what. */
    record PickupDay(LocalDate date, String label, int orders, List<PrepLine> prepare, List<OrderView> orderList) {}

    record PrepLine(String productName, int quantity) {}

    record StatusUpdate(@NotNull ShopOrder.Status status, @Size(max = 100) String trackingNumber,
                        @Size(max = 1000) String staffNote, boolean notifyCustomer) {}

    /** Statuses staff can move a paid order to. PENDING_PAYMENT is only ever set by checkout. */
    private static final Set<ShopOrder.Status> STAFF_STATUSES = EnumSet.of(ShopOrder.Status.PAID,
            ShopOrder.Status.PROCESSING, ShopOrder.Status.READY_FOR_PICKUP, ShopOrder.Status.SHIPPED,
            ShopOrder.Status.COMPLETED, ShopOrder.Status.CANCELLED);

    private final ProductRepository products;
    private final ProductPhotoRepository photos;
    private final CouponRepository coupons;
    private final ShopOrderRepository orders;
    private final ShopEmails emails;

    ShopAdminController(ProductRepository products, ProductPhotoRepository photos, CouponRepository coupons,
                        ShopOrderRepository orders, ShopEmails emails) {
        this.products = products;
        this.photos = photos;
        this.coupons = coupons;
        this.orders = orders;
        this.emails = emails;
    }

    @GetMapping("/products")
    List<ProductView> products() {
        return products.findAllByOrderBySortOrderAscNameAsc().stream().map(ProductView::of).toList();
    }

    @PostMapping("/products")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    ProductView createProduct(@Valid @RequestBody ProductForm f) {
        var p = new Product(f.name().strip());
        apply(p, f);
        return ProductView.of(products.save(p));
    }

    @PutMapping("/products/{id}")
    @Transactional
    ProductView updateProduct(@PathVariable UUID id, @Valid @RequestBody ProductForm f) {
        var p = product(id);
        apply(p, f);
        return ProductView.of(p);
    }

    /** Removes a product. Past orders keep its name and price. To stop selling it but keep it, untick "active". */
    @DeleteMapping("/products/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void deleteProduct(@PathVariable UUID id) {
        products.delete(product(id));
    }

    @PostMapping(path = "/products/{id}/photo", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Transactional
    ProductView uploadPhoto(@PathVariable UUID id, @RequestPart("file") MultipartFile file) throws IOException {
        var p = product(id);
        if (file.isEmpty()) throw bad("Choose a photo to upload.");
        if (file.getSize() > MAX_PHOTO_BYTES) throw bad("That photo is too large. Please use one under 3 MB.");
        byte[] data = file.getBytes();
        String type = imageType(data);
        if (type == null) throw bad("Please upload a JPEG, PNG or WebP photo.");
        var photo = photos.findById(id).orElseGet(() -> new ProductPhoto(id));
        photo.replace(type, data);
        photos.save(photo);
        p.photoChanged();
        log.info("Photo uploaded for gift shop product {} ({} bytes)", id, data.length);
        return ProductView.of(p);
    }

    @DeleteMapping("/products/{id}/photo")
    @Transactional
    ProductView deletePhoto(@PathVariable UUID id) {
        var p = product(id);
        photos.findById(id).ifPresent(photos::delete);
        p.photoRemoved();
        return ProductView.of(p);
    }

    @GetMapping("/coupons")
    List<CouponView> coupons() {
        return coupons.findAllByOrderByCreatedAtDesc().stream().map(CouponView::of).toList();
    }

    @PostMapping("/coupons")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    CouponView createCoupon(@Valid @RequestBody CouponForm f) {
        String code = f.code().strip().toUpperCase(Locale.ROOT);
        if (coupons.findByCode(code).isPresent()) throw bad("There is already a coupon " + code + ".");
        var c = new Coupon(code);
        apply(c, f);
        return CouponView.of(coupons.save(c));
    }

    @PutMapping("/coupons/{id}")
    @Transactional
    CouponView updateCoupon(@PathVariable UUID id, @Valid @RequestBody CouponForm f) {
        var c = coupons.findById(id).orElseThrow(() -> notFound("Coupon"));
        String code = f.code().strip().toUpperCase(Locale.ROOT);
        coupons.findByCode(code).filter(other -> !other.getId().equals(id))
                .ifPresent(other -> { throw bad("There is already a coupon " + code + "."); });
        c.setCode(code);
        apply(c, f);
        return CouponView.of(c);
    }

    @DeleteMapping("/coupons/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void deleteCoupon(@PathVariable UUID id) {
        coupons.delete(coupons.findById(id).orElseThrow(() -> notFound("Coupon")));
    }

    /** Orders, newest first. Without a status filter, unpaid checkouts (abandoned at Stripe) are left out. */
    @GetMapping("/orders")
    @Transactional(readOnly = true)
    Page<OrderView> orders(@RequestParam(required = false) ShopOrder.Status status,
                           @RequestParam(required = false) String q,
                           @RequestParam(required = false) LocalDate pickup,
                           @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size) {
        String like = q == null || q.isBlank() ? null : "%" + q.strip().toLowerCase(Locale.ROOT) + "%";
        var pageable = PageRequest.of(page, Math.min(size, 100), Sort.by(Sort.Direction.DESC, "createdAt"));
        return (pickup == null ? orders.search(status, like, pageable) : orders.searchPickup(pickup, status, like, pageable))
                .map(OrderView::of);
    }

    /** Sundays with Maha Prasad orders (from last week on), soonest first, for the orders page's filter. */
    @GetMapping("/prasad/pickups")
    @Transactional(readOnly = true)
    List<LocalDate> prasadPickups() {
        return orders.pickupDatesFrom(LocalDate.now(TenantContext.require().zone()).minusWeeks(1));
    }

    /** The kitchen's list for one Sunday: totals per item and the paid orders to hand out. */
    @GetMapping("/prasad/pickups/{date}")
    @Transactional(readOnly = true)
    PickupDay prasadPickup(@PathVariable LocalDate date) {
        var list = orders.toCollectOn(date);
        var totals = new java.util.TreeMap<String, Integer>(String.CASE_INSENSITIVE_ORDER);
        for (var o : list) for (var i : o.getItems()) totals.merge(i.getProductName(), i.getQuantity(), Integer::sum);
        return new PickupDay(date, PrasadPickup.describe(date), list.size(),
                totals.entrySet().stream().map(e -> new PrepLine(e.getKey(), e.getValue())).toList(),
                list.stream().map(OrderView::of).toList());
    }

    @GetMapping("/orders/{id}")
    @Transactional(readOnly = true)
    OrderView order(@PathVariable UUID id) {
        return OrderView.of(orders.findById(id).orElseThrow(() -> notFound("Order")));
    }

    /**
     * Moves an order along (e.g. Ready for pickup, Shipped). Cancelling a paid order puts its items back in stock;
     * the refund itself is made in the Stripe dashboard.
     */
    @PutMapping("/orders/{id}/status")
    @Transactional
    OrderView updateStatus(@PathVariable UUID id, @Valid @RequestBody StatusUpdate u) {
        var o = orders.findById(id).orElseThrow(() -> notFound("Order"));
        if (!STAFF_STATUSES.contains(u.status())) throw bad("Choose one of the order statuses.");
        if (o.getStatus() == ShopOrder.Status.CANCELLED && u.status() != ShopOrder.Status.CANCELLED) {
            throw bad("This order was cancelled. Ask the customer to place a new order instead.");
        }
        if (o.getStatus() == ShopOrder.Status.PENDING_PAYMENT && u.status() != ShopOrder.Status.CANCELLED) {
            throw bad("This order hasn't been paid. It can only be cancelled.");
        }
        boolean changed = o.getStatus() != u.status();
        if (u.status() == ShopOrder.Status.CANCELLED && o.getStatus().holdsStock() && !o.isStockRestored()) {
            var byId = products.lockAll(o.getItems().stream().map(OrderItem::getProductId)
                    .filter(java.util.Objects::nonNull).toList());
            for (OrderItem item : o.getItems()) {
                byId.stream().filter(p -> p.getId().equals(item.getProductId())).findFirst()
                        .ifPresent(p -> p.putBackInStock(item.getQuantity()));
            }
            o.stockRestored();
        }
        o.setStatus(u.status());
        o.setTrackingNumber(Shop.blankToNull(u.trackingNumber()));
        o.setStaffNote(Shop.blankToNull(u.staffNote()));
        orders.flush();
        boolean wasPaid = o.getPaidAt() != null;
        if (changed && u.notifyCustomer() && wasPaid) Shop.afterCommit(() -> emails.statusChanged(o));
        log.info("Gift shop order {} is now {}", o.getOrderNumber(), u.status());
        return OrderView.of(o);
    }

    // ---- helpers ---------------------------------------------------------------------------------------------

    private Product product(UUID id) {
        return products.findById(id).orElseThrow(() -> notFound("Product"));
    }

    private static void apply(Product p, ProductForm f) {
        p.setName(f.name().strip());
        p.setDescription(Shop.blankToNull(f.description()));
        p.setPrice(f.price().setScale(2, java.math.RoundingMode.HALF_UP));
        p.setShippingCost(f.shippingCost().setScale(2, java.math.RoundingMode.HALF_UP));
        p.setStockQty(f.stockQty());
        p.setActive(f.active());
        p.setSortOrder(f.sortOrder());
        p.setCategory(f.category());
    }

    private static void apply(Coupon c, CouponForm f) {
        c.setPercentOff(f.percentOff());
        c.setActive(f.active());
        c.setExpiresOn(f.expiresOn());
        c.setMaxUses(f.maxUses());
    }

    /** The photo's real type from its first bytes (never trusts the file name or the browser's claim). */
    static String imageType(byte[] d) {
        if (d.length > 3 && (d[0] & 0xFF) == 0xFF && (d[1] & 0xFF) == 0xD8 && (d[2] & 0xFF) == 0xFF) return "image/jpeg";
        if (d.length > 8 && (d[0] & 0xFF) == 0x89 && d[1] == 'P' && d[2] == 'N' && d[3] == 'G') return "image/png";
        if (d.length > 12 && d[0] == 'R' && d[1] == 'I' && d[2] == 'F' && d[3] == 'F'
                && d[8] == 'W' && d[9] == 'E' && d[10] == 'B' && d[11] == 'P') return "image/webp";
        return null;
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static ResponseStatusException notFound(String what) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, what + " not found");
    }
}
