package com.sevadesk.shop;

import com.sevadesk.platform.TenantScopedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.math.BigDecimal;

/** Something sold in the gift shop. Only active products with stock can be bought. */
@Entity
@Table(name = "shop_product")
public class Product extends TenantScopedEntity {

    private String name;
    private String description;
    private BigDecimal price;
    @Column(name = "shipping_cost") private BigDecimal shippingCost = BigDecimal.ZERO;
    @Column(name = "stock_qty") private int stockQty;
    private boolean active = true;
    @Column(name = "sort_order") private int sortOrder;
    @Column(name = "image_version") private int imageVersion;

    protected Product() {}

    Product(String name) {
        this.name = name;
    }

    public String getName() { return name; }
    void setName(String v) { name = v; }
    public String getDescription() { return description; }
    void setDescription(String v) { description = v; }
    public BigDecimal getPrice() { return price; }
    void setPrice(BigDecimal v) { price = v; }
    public BigDecimal getShippingCost() { return shippingCost; }
    void setShippingCost(BigDecimal v) { shippingCost = v; }
    public int getStockQty() { return stockQty; }
    void setStockQty(int v) { stockQty = v; }
    public boolean isActive() { return active; }
    void setActive(boolean v) { active = v; }
    public int getSortOrder() { return sortOrder; }
    void setSortOrder(int v) { sortOrder = v; }
    public int getImageVersion() { return imageVersion; }
    void photoChanged() { imageVersion++; }
    void photoRemoved() { imageVersion = 0; }

    public boolean hasPhoto() { return imageVersion > 0; }

    /** Public address of the photo; the version makes browsers fetch a new photo after an upload. */
    public String getPhotoUrl() {
        return hasPhoto() ? "/gift-shop/photos/" + getId() + "?v=" + imageVersion : null;
    }

    public boolean isInStock() { return stockQty > 0; }

    void takeFromStock(int qty) { stockQty = Math.max(0, stockQty - qty); }

    void putBackInStock(int qty) { stockQty += qty; }
}
