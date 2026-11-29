package com.sevadesk.shop;

import com.sevadesk.platform.TenantScopedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.util.UUID;

/** One product line on an order, with the price and shipping cost at the time of ordering. */
@Entity
@Table(name = "shop_order_item")
public class OrderItem extends TenantScopedEntity {

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "order_id")
    private ShopOrder order;
    @Column(name = "product_id") private UUID productId;
    @Column(name = "product_name") private String productName;
    @Column(name = "unit_price") private BigDecimal unitPrice;
    @Column(name = "unit_shipping") private BigDecimal unitShipping;
    private int quantity;

    protected OrderItem() {}

    OrderItem(UUID productId, String productName, BigDecimal unitPrice, BigDecimal unitShipping, int quantity) {
        this.productId = productId;
        this.productName = productName;
        this.unitPrice = unitPrice;
        this.unitShipping = unitShipping;
        this.quantity = quantity;
    }

    void setOrder(ShopOrder order) { this.order = order; }
    public UUID getProductId() { return productId; }
    public String getProductName() { return productName; }
    public BigDecimal getUnitPrice() { return unitPrice; }
    public BigDecimal getUnitShipping() { return unitShipping; }
    public int getQuantity() { return quantity; }
    public BigDecimal getLineTotal() { return unitPrice.multiply(BigDecimal.valueOf(quantity)); }
}
