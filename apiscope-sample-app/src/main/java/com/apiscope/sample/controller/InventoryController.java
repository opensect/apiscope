package com.apiscope.sample.controller;

import com.apiscope.sample.common.RequestBodies;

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
 * Inventory &amp; Warehouse API — warehouse management, stock levels, transfers, and alerts.
 * Backed by real H2 database queries via {@link ProductCatalogDao}.
 */
@RestController
@RequestMapping("/api/v1/inventory")
public class InventoryController {

    private final ProductCatalogDao productCatalogDao;

    public InventoryController(ProductCatalogDao productCatalogDao) {
        this.productCatalogDao = productCatalogDao;
    }

    /** Returns real stock levels from the database, optionally filtered by SKU or warehouse. */
    @GetMapping("/stock")
    public ResponseEntity<Map<String, Object>> getStockLevels(
            @RequestParam(required = false) String sku,
            @RequestParam(required = false) String warehouseId) {

        List<Product> products;
        if (sku != null && !sku.isBlank()) {
            // Both filters apply when both are sent: a SKU stored in a
            // different warehouse is not a match for this warehouse.
            products = productCatalogDao.findBySku(sku)
                    .filter(p -> warehouseId == null || warehouseId.isBlank()
                            || warehouseId.equals(p.getWarehouseId()))
                    .map(List::of).orElse(List.of());
        } else if (warehouseId != null && !warehouseId.isBlank()) {
            products = productCatalogDao.findByWarehouseId(warehouseId);
        } else {
            products = productCatalogDao.findByStatus("ACTIVE");
        }

        int totalStock = products.stream().mapToInt(p -> p.getStockQuantity() != null ? p.getStockQuantity() : 0).sum();
        List<Map<String, Object>> items = products.stream().map(p -> {
            Map<String, Object> m = new HashMap<>();
            m.put("sku",           p.getSku());
            m.put("name",          p.getName());
            m.put("warehouseId",   p.getWarehouseId());
            m.put("stockQuantity", p.getStockQuantity());
            m.put("reorderLevel",  p.getReorderLevel());
            m.put("status",        p.getStatus());
            return m;
        }).collect(Collectors.toList());

        // HashMap, not Map.of: sku is optional and Map.of throws NPE on a null value,
        // which crashed all-stock and by-warehouse requests.
        Map<String, Object> body = new HashMap<>();
        body.put("sku",        sku);
        body.put("totalStock", totalStock);
        body.put("items",      items);
        return ResponseEntity.ok(body);
    }

    @PostMapping("/transfers")
    public ResponseEntity<Map<String, Object>> createTransfer(@RequestBody(required = false) Map<String, Object> request) {
        request = RequestBodies.orEmpty(request);
        return ResponseEntity.status(201).body(Map.of(
                "transferId",       UUID.randomUUID().toString(),
                "status",           "PENDING",
                "estimatedArrival", java.time.LocalDate.now().plusDays(5).toString()
        ));
    }

    @GetMapping("/transfers/{transferId}")
    public ResponseEntity<Map<String, Object>> getTransfer(@PathVariable String transferId) {
        return ResponseEntity.ok(Map.of(
                "transferId", transferId,
                "status",     "IN_TRANSIT",
                "sku",        "P001",
                "quantity",   100
        ));
    }

    @GetMapping("/warehouses")
    public ResponseEntity<Map<String, Object>> listWarehouses() {
        // Derive warehouse list dynamically from product data
        List<String> warehouseIds = productCatalogDao.findAll().stream()
                .map(Product::getWarehouseId)
                .filter(w -> w != null)
                .distinct()
                .sorted()
                .collect(Collectors.toList());
        List<Map<String, Object>> warehouses = warehouseIds.stream().map(wid -> {
            long count = productCatalogDao.findByWarehouseId(wid).stream()
                    .mapToInt(p -> p.getStockQuantity() != null ? p.getStockQuantity() : 0).sum();
            Map<String, Object> w = new HashMap<>();
            w.put("warehouseId", wid);
            w.put("totalStock", count);
            return w;
        }).collect(Collectors.toList());
        return ResponseEntity.ok(Map.of("warehouses", warehouses));
    }

    @PostMapping("/adjustments")
    public ResponseEntity<Map<String, Object>> adjustStock(@RequestBody(required = false) Map<String, Object> request) {
        request = RequestBodies.orEmpty(request);
        if (request == null || !(request.get("sku") instanceof String sku) || sku.isBlank()) {
            return badRequest("sku is required and must be a non-blank string");
        }
        Object deltaValue = request.get("delta");
        if (!(deltaValue instanceof Number n) || !Double.isFinite(n.doubleValue())
                || n.doubleValue() != Math.rint(n.doubleValue())
                || n.doubleValue() < Integer.MIN_VALUE || n.doubleValue() > Integer.MAX_VALUE) {
            return badRequest("delta is required and must be a whole number");
        }
        int delta = (int) n.doubleValue();
        Object reasonValue = request.get("reason");
        if (reasonValue != null && !(reasonValue instanceof String)) {
            return badRequest("reason must be a string");
        }
        String reason = reasonValue instanceof String r && !r.isBlank() ? r : "AUDIT";

        var existing = productCatalogDao.findBySku(sku);
        if (existing.isEmpty()) {
            Map<String, Object> body = new HashMap<>();
            body.put("error", "Product not found: " + sku);
            body.put("sku", sku);
            return ResponseEntity.status(404).body(body);
        }
        Product product = existing.get();
        if ("DEACTIVATED".equals(product.getStatus())) {
            Map<String, Object> body = new HashMap<>();
            body.put("error", "Product " + sku + " is DEACTIVATED; "
                    + "its stock cannot be adjusted");
            body.put("sku", sku);
            return ResponseEntity.status(409).body(body);
        }
        int stockBefore = product.getStockQuantity() != null
                ? product.getStockQuantity() : 0;
        // Atomic update (clamped at zero in SQL): no read-modify-write race.
        int updated = productCatalogDao.adjustStockBySku(sku, delta);
        if (updated == 0) {
            Map<String, Object> body = new HashMap<>();
            body.put("error", "Product not found: " + sku);
            body.put("sku", sku);
            return ResponseEntity.status(404).body(body);
        }
        Integer newStock = productCatalogDao.findBySku(sku)
                .map(Product::getStockQuantity).orElse(null);
        int appliedDelta = (newStock != null ? newStock : 0) - stockBefore;
        Map<String, Object> body = new HashMap<>();
        body.put("adjustmentId",    UUID.randomUUID().toString());
        body.put("sku",             sku);
        body.put("delta",           delta);
        // The clamp is reported, not silent: appliedDelta is what really
        // happened, clamped says the zero floor ate part of the delta.
        body.put("appliedDelta",    appliedDelta);
        body.put("clamped",         appliedDelta != delta);
        body.put("reason",          reason);
        // Honest: there is no stock-movement table in this demo, so the
        // reason is echoed for the caller but not persisted.
        body.put("reasonPersisted", false);
        body.put("newStockQuantity", newStock);
        return ResponseEntity.ok(body);
    }

    private ResponseEntity<Map<String, Object>> badRequest(String message) {
        Map<String, Object> body = new HashMap<>();
        body.put("error", message);
        return ResponseEntity.badRequest().body(body);
    }

    /**
     * Real low-stock alerts. Without an explicit {@code threshold}, each
     * product is compared against its own reorder level (stock at or below
     * it alerts); with one, stock below the threshold alerts. Deactivated
     * products never alert.
     */
    @GetMapping("/alerts/low-stock")
    public ResponseEntity<Map<String, Object>> getLowStockAlerts(
            @RequestParam(required = false) String warehouseId,
            @RequestParam(required = false) Integer threshold) {

        if (threshold != null && threshold < 0) {
            return badRequest("threshold must be >= 0");
        }
        List<Product> candidates = threshold != null
                ? productCatalogDao.findByStockQuantityLessThan(threshold)
                : productCatalogDao.findAll();
        List<Map<String, Object>> alerts = candidates.stream()
                .filter(p -> !"DEACTIVATED".equals(p.getStatus()))
                .filter(p -> threshold != null
                        || (p.getStockQuantity() != null && p.getReorderLevel() != null
                                && p.getStockQuantity() <= p.getReorderLevel()))
                .filter(p -> warehouseId == null || warehouseId.equals(p.getWarehouseId()))
                .map(p -> {
                    Map<String, Object> a = new HashMap<>();
                    a.put("sku",           p.getSku());
                    a.put("name",          p.getName());
                    a.put("warehouseId",   p.getWarehouseId());
                    a.put("stockQuantity", p.getStockQuantity());
                    a.put("reorderLevel",  p.getReorderLevel());
                    return a;
                })
                .collect(Collectors.toList());

        Map<String, Object> body = new HashMap<>();
        body.put("alerts", alerts);
        body.put("threshold", threshold);
        body.put("basis", threshold != null ? "threshold" : "reorderLevel");
        body.put("count", alerts.size());
        return ResponseEntity.ok(body);
    }

    @PutMapping("/reorder-rules")
    public ResponseEntity<Map<String, Object>> setReorderRule(@RequestBody(required = false) Map<String, Object> request) {
        request = RequestBodies.orEmpty(request);
        return ResponseEntity.ok(Map.of("ruleId", UUID.randomUUID().toString(), "saved", true));
    }

    @GetMapping("/reports/valuation")
    public ResponseEntity<Map<String, Object>> getValuationReport(
            @RequestParam(required = false) String warehouseId,
            @RequestParam(defaultValue = "FIFO") String valuationMethod) {
        // No cost layers are stored, so only the current-price (FIFO-labelled)
        // valuation can be computed honestly; other methods are rejected
        // instead of silently returning the same number under a new label.
        if (valuationMethod == null || !"FIFO".equalsIgnoreCase(valuationMethod.trim())) {
            return badRequest("valuationMethod '" + valuationMethod
                    + "' is not supported: this demo stores no cost layers, "
                    + "so only FIFO (current price x stock) is available");
        }
        List<Product> products = (warehouseId != null
                ? productCatalogDao.findByWarehouseId(warehouseId)
                : productCatalogDao.findAll()).stream()
                .filter(p -> !"DEACTIVATED".equals(p.getStatus()))
                .collect(Collectors.toList());
        double totalValue = products.stream()
                .mapToDouble(p -> (p.getPrice() != null ? p.getPrice() : 0.0) *
                                  (p.getStockQuantity() != null ? p.getStockQuantity() : 0))
                .sum();
        return ResponseEntity.ok(Map.of(
                "totalValue",       totalValue,
                "currency",         "USD",
                "valuationMethod",  "FIFO",
                "asOf",             java.time.LocalDate.now().toString()
        ));
    }

    @PostMapping("/receipts")
    public ResponseEntity<Map<String, Object>> receiveShipment(@RequestBody(required = false) Map<String, Object> request) {
        request = RequestBodies.orEmpty(request);
        return ResponseEntity.ok(Map.of(
                "receiptId",       UUID.randomUUID().toString(),
                "purchaseOrderId", request.getOrDefault("purchaseOrderId", ""),
                "status",          "RECEIVED"
        ));
    }

    @GetMapping("/movements")
    public ResponseEntity<Map<String, Object>> getMovements(
            @RequestParam(required = false) String sku,
            @RequestParam(required = false) String warehouseId,
            @RequestParam(required = false) String fromDate,
            @RequestParam(required = false) String toDate,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return ResponseEntity.ok(Map.of("movements", List.of(), "total", 0));
    }
}
