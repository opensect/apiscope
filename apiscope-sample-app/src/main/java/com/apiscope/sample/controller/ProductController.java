package com.apiscope.sample.controller;

import com.apiscope.sample.entity.Product;
import com.apiscope.sample.repository.dao.ProductCatalogDao;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Product Catalog API — product CRUD, search, inventory, pricing, and reviews.
 * Backed by real H2 database queries via {@link ProductCatalogDao}.
 */
@RestController
@RequestMapping("/api/v1/products")
public class ProductController {

    private final ProductCatalogDao productCatalogDao;

    public ProductController(ProductCatalogDao productCatalogDao) {
        this.productCatalogDao = productCatalogDao;
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> createProduct(@RequestBody Map<String, Object> request) {
        if (request == null) {
            return badRequest("request body is required");
        }
        // Explicit type/range checks: wrong JSON types, explicit nulls, and
        // negative prices/stock are 400s, not ClassCastExceptions or corrupt rows.
        String sku;
        String name;
        String category;
        String warehouseId;
        Double price;
        Integer stock;
        try {
            sku         = optionalString(request, "sku");
            name        = optionalString(request, "name");
            category    = optionalString(request, "category");
            warehouseId = optionalString(request, "warehouseId");
            price       = optionalPrice(request, "price");
            stock       = optionalNonNegativeInt(request, "stockQuantity");
        } catch (IllegalArgumentException e) {
            return badRequest(e.getMessage());
        }

        Product p = new Product();
        p.setSku(sku != null ? sku : "SKU-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase());
        p.setName(name != null ? name : "New Product");
        p.setCategory(category != null ? category : "Uncategorised");
        p.setPrice(price != null ? price : 0.0);
        p.setStockQuantity(stock != null ? stock : 0);
        p.setWarehouseId(warehouseId != null ? warehouseId : "WH-EAST-01");
        p.setReorderLevel(10);
        p.setStatus("DRAFT");
        productCatalogDao.save(p);
        return ResponseEntity.status(201).body(Map.of(
                "productId", p.getId(),
                "sku",       p.getSku(),
                "status",    "DRAFT"
        ));
    }

    @GetMapping("/{productId}")
    public ResponseEntity<Map<String, Object>> getProduct(@PathVariable Long productId) {
        return productCatalogDao.findById(productId)
                .map(p -> ResponseEntity.ok(toMap(p)))
                .orElse(ResponseEntity.notFound().build());
    }

    @PutMapping("/{productId}")
    public ResponseEntity<Map<String, Object>> updateProduct(
            @PathVariable Long productId,
            @RequestBody Map<String, Object> request) {
        if (request == null) {
            return badRequest("request body is required");
        }
        String name;
        String category;
        Double price;
        try {
            name     = optionalString(request, "name");
            category = optionalString(request, "category");
            price    = optionalPrice(request, "price");
        } catch (IllegalArgumentException e) {
            return badRequest(e.getMessage());
        }
        // One atomic UPDATE (null parameter = leave unchanged): concurrent
        // updates to different fields no longer overwrite each other.
        int updated = productCatalogDao.updateProductFields(productId, name, price, category);
        if (updated == 0) {
            return ResponseEntity.notFound().build();
        }
        Map<String, Object> body = new HashMap<>();
        body.put("productId", productId);
        body.put("updated", true);
        return ResponseEntity.ok(body);
    }

    @DeleteMapping("/{productId}")
    public ResponseEntity<Map<String, Object>> deactivateProduct(@PathVariable Long productId) {
        int updated = productCatalogDao.updateStatus(productId, "DEACTIVATED");
        if (updated == 0) {
            return ResponseEntity.notFound().build();
        }
        Map<String, Object> body = new HashMap<>();
        body.put("productId", productId);
        body.put("status", "DEACTIVATED");
        return ResponseEntity.ok(body);
    }

    /** Search products — filter by category; price range applied in-memory for simplicity. */
    @GetMapping("/search")
    public ResponseEntity<Map<String, Object>> searchProducts(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) Double minPrice,
            @RequestParam(required = false) Double maxPrice,
            @RequestParam(defaultValue = "true") boolean inStock,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "relevance") String sortBy) {

        if (page < 0 || size < 1) {
            return badRequest("page must be >= 0 and size must be >= 1");
        }
        List<Product> base = (category != null && !category.isBlank())
                ? productCatalogDao.findByCategory(category)
                : productCatalogDao.findAll();

        // Count all matches before paging, so total is not just the page size.
        // Null price/stock/name/sku in a row must not NPE the whole search.
        List<Product> matching = base.stream()
                .filter(p -> q == null
                        || (p.getName() != null && p.getName().toLowerCase().contains(q.toLowerCase()))
                        || (p.getSku() != null && p.getSku().toLowerCase().contains(q.toLowerCase())))
                .filter(p -> minPrice == null || (p.getPrice() != null && p.getPrice() >= minPrice))
                .filter(p -> maxPrice == null || (p.getPrice() != null && p.getPrice() <= maxPrice))
                .filter(p -> !inStock || (p.getStockQuantity() != null && p.getStockQuantity() > 0))
                .collect(Collectors.toList());
        List<Map<String, Object>> results = matching.stream()
                .skip((long) page * size)
                .limit(size)
                .map(this::toMap)
                .collect(Collectors.toList());

        return ResponseEntity.ok(Map.of("results", results, "total", matching.size(), "page", page, "size", size));
    }

    @PatchMapping("/{productId}/stock")
    public ResponseEntity<Map<String, Object>> updateStock(
            @PathVariable Long productId,
            @RequestBody Map<String, Object> request) {
        if (request == null || !request.containsKey("stockQuantity")) {
            return badRequest("stockQuantity is required and must be a whole number >= 0");
        }
        Integer newQty;
        try {
            newQty = optionalNonNegativeInt(request, "stockQuantity");
        } catch (IllegalArgumentException e) {
            return badRequest(e.getMessage());
        }
        // Atomic UPDATE: no read-modify-write race with concurrent stock changes.
        int updated = productCatalogDao.updateStockQuantity(productId, newQty);
        if (updated == 0) {
            return ResponseEntity.notFound().build();
        }
        Map<String, Object> body = new HashMap<>();
        body.put("productId", productId);
        body.put("newStockQuantity", newQty);
        return ResponseEntity.ok(body);
    }

    @GetMapping("/{productId}/stock/history")
    public ResponseEntity<Map<String, Object>> getStockHistory(
            @PathVariable Long productId,
            @RequestParam(required = false) String fromDate,
            @RequestParam(required = false) String toDate,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return ResponseEntity.ok(Map.of("productId", productId, "movements", List.of()));
    }

    @PostMapping("/{productId}/reviews")
    public ResponseEntity<Map<String, Object>> addReview(
            @PathVariable Long productId,
            @RequestBody Map<String, Object> request) {
        return ResponseEntity.status(201).body(Map.of(
                "reviewId",  UUID.randomUUID().toString(),
                "productId", productId,
                "rating",    request.getOrDefault("rating", 5),
                "status",    "PENDING_MODERATION"
        ));
    }

    @GetMapping("/{productId}/reviews")
    public ResponseEntity<Map<String, Object>> getReviews(
            @PathVariable Long productId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size,
            @RequestParam(defaultValue = "recent") String sortBy) {
        return ResponseEntity.ok(Map.of(
                "productId",     productId,
                "reviews",       List.of(),
                "averageRating", 4.5,
                "totalReviews",  0
        ));
    }

    @PutMapping("/{productId}/pricing")
    public ResponseEntity<Map<String, Object>> updatePricing(
            @PathVariable Long productId,
            @RequestBody Map<String, Object> request) {
        if (request == null || !request.containsKey("price")) {
            return badRequest("price is required and must be a number >= 0");
        }
        Double newPrice;
        Double salePrice;
        try {
            newPrice  = optionalPrice(request, "price");
            salePrice = optionalPrice(request, "salePrice");
        } catch (IllegalArgumentException e) {
            return badRequest(e.getMessage());
        }
        // Atomic UPDATE: no read-modify-write race with concurrent price changes.
        int updated = productCatalogDao.updatePrice(productId, newPrice);
        if (updated == 0) {
            return ResponseEntity.notFound().build();
        }
        Map<String, Object> resp = new HashMap<>();
        resp.put("productId",    productId);
        resp.put("price",        newPrice);
        resp.put("salePrice",    salePrice);
        resp.put("priceUpdated", true);
        return ResponseEntity.ok(resp);
    }

    // ── Helpers ────────────────────────────────────────────────────────────────
    // Each returns null when the field is absent, and throws
    // IllegalArgumentException (turned into a 400 by the caller) when the
    // field is present but has the wrong type, is null, or is out of range.

    private String optionalString(Map<String, Object> request, String field) {
        if (!request.containsKey(field)) {
            return null;
        }
        Object value = request.get(field);
        if (!(value instanceof String s) || s.isBlank()) {
            throw new IllegalArgumentException(field + " must be a non-blank string");
        }
        return s;
    }

    private Double optionalPrice(Map<String, Object> request, String field) {
        if (!request.containsKey(field)) {
            return null;
        }
        Object value = request.get(field);
        if (!(value instanceof Number n) || !Double.isFinite(n.doubleValue()) || n.doubleValue() < 0) {
            throw new IllegalArgumentException(field + " must be a number >= 0");
        }
        return n.doubleValue();
    }

    private Integer optionalNonNegativeInt(Map<String, Object> request, String field) {
        if (!request.containsKey(field)) {
            return null;
        }
        Object value = request.get(field);
        if (!(value instanceof Number n) || !Double.isFinite(n.doubleValue())
                || n.doubleValue() != Math.rint(n.doubleValue())
                || n.doubleValue() < 0 || n.doubleValue() > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(field + " must be a whole number >= 0");
        }
        return (int) n.doubleValue();
    }

    private ResponseEntity<Map<String, Object>> badRequest(String message) {
        Map<String, Object> body = new HashMap<>();
        body.put("error", message);
        return ResponseEntity.badRequest().body(body);
    }

    private Map<String, Object> toMap(Product p) {
        Map<String, Object> m = new HashMap<>();
        m.put("productId",     p.getId());
        m.put("sku",           p.getSku());
        m.put("name",          p.getName());
        m.put("category",      p.getCategory());
        m.put("price",         p.getPrice());
        m.put("stockQuantity", p.getStockQuantity());
        m.put("warehouseId",   p.getWarehouseId());
        m.put("status",        p.getStatus());
        return m;
    }
}
