package com.apiscope.sample.repository.dao;

import com.apiscope.sample.entity.Product;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Spring Data JPA repository for {@link Product}.
 *
 * <p>Custom queries here are used by:
 * <ul>
 *   <li>{@link com.apiscope.sample.repository.InventoryRepository} — AOP-visible REPOSITORY layer</li>
 *   <li>{@link com.apiscope.sample.controller.ProductController} — product CRUD</li>
 *   <li>{@link com.apiscope.sample.controller.InventoryController} — warehouse stock & alerts</li>
 *   <li>{@link com.apiscope.sample.controller.AnalyticsController} — top-selling products</li>
 * </ul>
 */
public interface ProductCatalogDao extends JpaRepository<Product, Long> {

    /** Lookup by SKU (e.g. "P001") — used by the Flow Tracer checkout demo. */
    Optional<Product> findBySku(String sku);

    boolean existsBySku(String sku);

    /** All products in a given category. */
    List<Product> findByCategory(String category);

    /** Products whose current stock is below {@code threshold} — low-stock alerts. */
    List<Product> findByStockQuantityLessThan(int threshold);

    /** Filter by lifecycle status (ACTIVE / DEACTIVATED / DRAFT). */
    List<Product> findByStatus(String status);

    /** All products stored in a specific warehouse. */
    List<Product> findByWarehouseId(String warehouseId);

    /**
     * Atomically decrement stock only for an ACTIVE (purchasable) product with
     * sufficient quantity, and only for a positive quantity. Increments the
     * optimistic-locking version so a stale entity save cannot overwrite the
     * reservation. Returns rows updated (1 = success, 0 = not purchasable,
     * insufficient stock, or non-positive quantity).
     */
    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("UPDATE Product p SET p.stockQuantity = p.stockQuantity - :qty, p.version = p.version + 1 " +
           "WHERE p.sku = :sku AND p.status = 'ACTIVE' AND :qty > 0 AND p.stockQuantity >= :qty")
    int decrementStock(@Param("sku") String sku, @Param("qty") int qty);

    /**
     * Atomically adjust stock by {@code delta} (may be negative), clamped at
     * zero. Returns rows updated (0 = unknown SKU).
     */
    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("UPDATE Product p SET p.stockQuantity = " +
           "CASE WHEN COALESCE(p.stockQuantity, 0) + :delta < 0 THEN 0 " +
           "ELSE COALESCE(p.stockQuantity, 0) + :delta END, p.version = p.version + 1 " +
           "WHERE p.sku = :sku")
    int adjustStockBySku(@Param("sku") String sku, @Param("delta") int delta);

    /**
     * Atomically update the editable product fields; a {@code null} parameter
     * leaves that field unchanged. Returns rows updated (0 = unknown id).
     */
    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("UPDATE Product p SET p.name = COALESCE(:name, p.name), " +
           "p.price = COALESCE(:price, p.price), " +
           "p.category = COALESCE(:category, p.category), p.version = p.version + 1 " +
           "WHERE p.id = :id")
    int updateProductFields(@Param("id") Long id, @Param("name") String name,
                            @Param("price") Double price, @Param("category") String category);

    /** Atomically set the stock quantity. Returns rows updated (0 = unknown id). */
    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("UPDATE Product p SET p.stockQuantity = :qty, p.version = p.version + 1 WHERE p.id = :id")
    int updateStockQuantity(@Param("id") Long id, @Param("qty") int qty);

    /**
     * Atomically set the price and (when non-null) the sale price; a null
     * sale price leaves the stored one unchanged. Returns rows updated
     * (0 = unknown id).
     */
    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("UPDATE Product p SET p.price = :price, " +
           "p.salePrice = COALESCE(:salePrice, p.salePrice), " +
           "p.version = p.version + 1 WHERE p.id = :id")
    int updatePrice(@Param("id") Long id, @Param("price") double price,
                    @Param("salePrice") Double salePrice);

    /** Atomically set the lifecycle status. Returns rows updated (0 = unknown id). */
    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("UPDATE Product p SET p.status = :status, p.version = p.version + 1 WHERE p.id = :id")
    int updateStatus(@Param("id") Long id, @Param("status") String status);

    /**
     * Native query: ACTIVE products with at least one sale, ranked by total
     * units sold (ties broken by SKU so the order is deterministic) in
     * non-cancelled
     * orders created between {@code from} and {@code to} (inclusive).
     * The category filter (empty string = all categories, case-insensitive)
     * and the date range are applied in SQL before {@code LIMIT}, so the
     * result really is the top sellers within the requested category/period.
     * Returns rows of [sku, name, category, total_sold].
     */
    @Query(value = """
            SELECT p.sku, p.name, p.category, COALESCE(SUM(o.quantity), 0) AS total_sold
            FROM product p
            LEFT JOIN sales_order o ON p.id = o.product_id AND o.status != 'CANCELLED'
                AND o.created_date BETWEEN :from AND :to
            WHERE p.status = 'ACTIVE'
              AND (:category = '' OR LOWER(p.category) = LOWER(:category))
            GROUP BY p.id, p.sku, p.name, p.category
            HAVING COALESCE(SUM(o.quantity), 0) > 0
            ORDER BY total_sold DESC, p.sku ASC
            LIMIT :limit
            """, nativeQuery = true)
    List<Object[]> findTopSellingProducts(@Param("category") String category,
                                          @Param("from") LocalDate from,
                                          @Param("to") LocalDate to,
                                          @Param("limit") int limit);
}
