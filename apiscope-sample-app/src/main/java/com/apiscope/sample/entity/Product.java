package com.apiscope.sample.entity;

import jakarta.persistence.*;

/**
 * JPA entity representing a product in the catalogue.
 * Mapped to the {@code product} table which is auto-seeded via {@code data.sql}.
 */
@Entity
@Table(name = "product")
public class Product {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 64)
    private String sku;

    @Column(nullable = false, length = 200)
    private String name;

    private String category;
    private Double price;
    /** Optional sale price; when set it must not exceed {@link #price}. */
    private Double salePrice;
    private Integer stockQuantity;
    private String warehouseId;
    private Integer reorderLevel;

    /** ACTIVE | DRAFT | DEACTIVATED */
    private String status;

    /**
     * Optimistic-locking version. Schema is Hibernate-generated (create-drop),
     * and seed rows in data.sql set this to 0, so no migration is needed.
     * Bulk update queries in ProductCatalogDao increment it explicitly.
     */
    @Version
    @Column(nullable = false, columnDefinition = "bigint default 0")
    private Long version;

    // ── Getters & Setters ────────────────────────────────────────────────────

    public Long getId()                       { return id; }
    public void setId(Long id)               { this.id = id; }

    public String getSku()                   { return sku; }
    public void setSku(String sku)           { this.sku = sku; }

    public String getName()                  { return name; }
    public void setName(String name)         { this.name = name; }

    public String getCategory()              { return category; }
    public void setCategory(String category) { this.category = category; }

    public Double getPrice()                 { return price; }
    public void setPrice(Double price)       { this.price = price; }

    public Double getSalePrice()             { return salePrice; }
    public void setSalePrice(Double salePrice) { this.salePrice = salePrice; }

    public Integer getStockQuantity()                   { return stockQuantity; }
    public void setStockQuantity(Integer stockQuantity) { this.stockQuantity = stockQuantity; }

    public String getWarehouseId()                   { return warehouseId; }
    public void setWarehouseId(String warehouseId)   { this.warehouseId = warehouseId; }

    public Integer getReorderLevel()                    { return reorderLevel; }
    public void setReorderLevel(Integer reorderLevel)   { this.reorderLevel = reorderLevel; }

    public String getStatus()                { return status; }
    public void setStatus(String status)     { this.status = status; }

    public Long getVersion()                 { return version; }
    public void setVersion(Long version)     { this.version = version; }
}
