package com.sevadesk.shop;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface ProductRepository extends JpaRepository<Product, UUID> {

    List<Product> findAllByOrderBySortOrderAscNameAsc();

    List<Product> findByActiveTrueAndCategoryOrderBySortOrderAscNameAsc(Product.Category category);

    /** Locks the rows so two payments can't both take the last item. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Product p where p.id in :ids")
    List<Product> lockAll(@Param("ids") Collection<UUID> ids);
}

interface ProductPhotoRepository extends JpaRepository<ProductPhoto, UUID> {}

interface CouponRepository extends JpaRepository<Coupon, UUID> {

    @Query("select c from Coupon c where upper(c.code) = upper(:code)")
    Optional<Coupon> findByCode(@Param("code") String code);

    List<Coupon> findAllByOrderByCreatedAtDesc();
}

interface ShopOrderRepository extends JpaRepository<ShopOrder, UUID> {

    Optional<ShopOrder> findByOrderNumber(String orderNumber);

    Optional<ShopOrder> findByStripeSessionId(String sessionId);

    @Query("""
            select o from ShopOrder o
             where o.status <> com.sevadesk.shop.ShopOrder.Status.PENDING_PAYMENT
               and lower(o.customerEmail) = lower(:email)
             order by o.createdAt desc""")
    List<ShopOrder> findForCustomer(@Param("email") String email);

    @Query("""
            select o from ShopOrder o
             where (:status is null and o.status <> com.sevadesk.shop.ShopOrder.Status.PENDING_PAYMENT
                    or o.status = :status)
               and (:q is null or lower(o.orderNumber) like :q or lower(o.customerName) like :q
                    or lower(o.customerEmail) like :q)""")
    Page<ShopOrder> search(@Param("status") ShopOrder.Status status, @Param("q") String q, Pageable pageable);

    /** As {@link #search}, for the orders collected on one Sunday (Maha Prasad). */
    @Query("""
            select o from ShopOrder o
             where o.pickupDate = :pickup
               and (:status is null and o.status <> com.sevadesk.shop.ShopOrder.Status.PENDING_PAYMENT
                    or o.status = :status)
               and (:q is null or lower(o.orderNumber) like :q or lower(o.customerName) like :q
                    or lower(o.customerEmail) like :q)""")
    Page<ShopOrder> searchPickup(@Param("pickup") java.time.LocalDate pickup, @Param("status") ShopOrder.Status status,
                                 @Param("q") String q, Pageable pageable);

    /** Paid (not cancelled) orders to collect on this Sunday: the kitchen's list. */
    @Query("""
            select o from ShopOrder o
             where o.pickupDate = :pickup
               and o.status not in (com.sevadesk.shop.ShopOrder.Status.PENDING_PAYMENT,
                                    com.sevadesk.shop.ShopOrder.Status.CANCELLED)
             order by o.customerName""")
    List<ShopOrder> toCollectOn(@Param("pickup") java.time.LocalDate pickup);

    /** The Sundays with Maha Prasad orders, from the given day on, soonest first. */
    @Query("""
            select distinct o.pickupDate from ShopOrder o
             where o.pickupDate >= :from
               and o.status <> com.sevadesk.shop.ShopOrder.Status.PENDING_PAYMENT
             order by o.pickupDate""")
    List<java.time.LocalDate> pickupDatesFrom(@Param("from") java.time.LocalDate from);

    @Query(value = "select nextval('shop_order_number_seq')", nativeQuery = true)
    long nextNumber();
}

interface LoginTokenRepository extends JpaRepository<LoginToken, UUID> {

    Optional<LoginToken> findByTokenHash(String tokenHash);

    @Query("select count(t) from LoginToken t where lower(t.email) = lower(:email) and t.createdAt > :since")
    long countRecent(@Param("email") String email, @Param("since") Instant since);
}
