package com.apiscope.sample.controller;

import com.apiscope.sample.common.RequestBodies;

import com.apiscope.sample.entity.Payment;
import com.apiscope.sample.entity.SalesOrder;
import com.apiscope.sample.repository.dao.PaymentRecordDao;
import com.apiscope.sample.repository.dao.ProductCatalogDao;
import com.apiscope.sample.repository.dao.SalesOrderDao;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Order Management API — create, track, cancel, and return orders.
 * Backed by real H2 database queries via {@link SalesOrderDao}.
 */
@RestController
@RequestMapping("/api/v1/orders")
public class OrderController {

    private final SalesOrderDao salesOrderDao;
    private final ProductCatalogDao productCatalogDao;
    private final PaymentRecordDao paymentRecordDao;

    public OrderController(SalesOrderDao salesOrderDao,
                           ProductCatalogDao productCatalogDao,
                           PaymentRecordDao paymentRecordDao) {
        this.salesOrderDao = salesOrderDao;
        this.productCatalogDao = productCatalogDao;
        this.paymentRecordDao = paymentRecordDao;
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> createOrder(@RequestBody(required = false) Map<String, Object> request) {
        request = RequestBodies.orEmpty(request);
        return ResponseEntity.status(201).body(Map.of(
                "orderId",           UUID.randomUUID().toString(),
                "status",            "PENDING",
                "estimatedDelivery", java.time.LocalDate.now().plusDays(3).toString()
        ));
    }

    /** Returns a real order from the database by its numeric ID or order reference. */
    @GetMapping("/{orderId}")
    public ResponseEntity<Map<String, Object>> getOrder(@PathVariable String orderId) {
        return salesOrderDao.findByOrderRef(orderId)
                .map(o -> ResponseEntity.ok(toMap(o)))
                .orElse(ResponseEntity.notFound().build());
    }

    /** Returns all real orders placed by a customer (by customer ID). */
    @GetMapping("/customer/{customerId}")
    public ResponseEntity<Map<String, Object>> getCustomerOrders(
            @PathVariable Long customerId,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {

        if (page < 0 || size < 1) {
            return badRequest("page must be >= 0 and size must be >= 1");
        }
        List<SalesOrder> orders = salesOrderDao.findByCustomerId(customerId);
        // Count all matches before paging, so total is not just the page size.
        List<SalesOrder> matching = orders.stream()
                .filter(o -> status == null
                        || (o.getStatus() != null && o.getStatus().equalsIgnoreCase(status)))
                .collect(Collectors.toList());
        List<Map<String, Object>> filtered = matching.stream()
                .skip((long) page * size)
                .limit(size)
                .map(this::toMap)
                .collect(Collectors.toList());

        return ResponseEntity.ok(Map.of("customerId", customerId, "orders", filtered, "total", matching.size()));
    }

    /**
     * Cancel an order. Only CONFIRMED (not yet shipped) orders can be
     * cancelled; the state check is part of the atomic UPDATE, so concurrent
     * or repeated cancels cannot initiate a second refund. Repeating a
     * cancel on an already-cancelled order is idempotent (200,
     * refundInitiated=false); SHIPPED/DELIVERED orders return 409.
     */
    @Transactional
    @PostMapping("/{orderId}/cancel")
    public ResponseEntity<Map<String, Object>> cancelOrder(
            @PathVariable String orderId,
            @RequestBody(required = false) Map<String, Object> request) {
        request = RequestBodies.orEmpty(request);
        java.util.Optional<SalesOrder> existing = salesOrderDao.findByOrderRef(orderId);
        if (existing.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        SalesOrder order = existing.get();
        String status = order.getStatus();
        if ("CANCELLED".equals(status)) {
            return ResponseEntity.ok(cancelBody(orderId, "CANCELLED", false));
        }
        if (!"CONFIRMED".equals(status)) {
            return cancelConflict(orderId, status);
        }
        int updated = salesOrderDao.cancelOrder(orderId);
        if (updated == 0) {
            // Lost a race with another cancel/update — report the current state.
            String current = salesOrderDao.findByOrderRef(orderId)
                    .map(SalesOrder::getStatus).orElse(null);
            if ("CANCELLED".equals(current)) {
                return ResponseEntity.ok(cancelBody(orderId, "CANCELLED", false));
            }
            return cancelConflict(orderId, current);
        }
        // Cancelling must undo what checkout did: put the reserved stock
        // back and mark the payment refunded. refundInitiated is true
        // only when a payment actually existed to refund — it used to be
        // a bare claim with no refund or restock behind it.
        int restocked = restock(order);
        boolean refundInitiated = refundPayments(orderId);
        Map<String, Object> body = cancelBody(orderId, "CANCELLED", refundInitiated);
        body.put("restockedQuantity", restocked);
        body.put("refundStatus", refundInitiated ? "REFUNDED" : "NO_PAYMENT_FOUND");
        return ResponseEntity.ok(body);
    }

    private int restock(SalesOrder order) {
        if (order.getProductId() == null || order.getQuantity() == null
                || order.getQuantity() <= 0) {
            return 0;
        }
        return productCatalogDao.findById(order.getProductId())
                .map(product -> productCatalogDao.adjustStockBySku(
                        product.getSku(), order.getQuantity()) == 1
                        ? order.getQuantity() : 0)
                .orElse(0);
    }

    private boolean refundPayments(String orderId) {
        boolean refunded = false;
        for (Payment payment : paymentRecordDao.findByOrderRef(orderId)) {
            if ("AUTHORISED".equals(payment.getStatus())
                    || "CAPTURED".equals(payment.getStatus())) {
                payment.setStatus("REFUNDED");
                paymentRecordDao.save(payment);
                refunded = true;
            }
        }
        return refunded;
    }

    private Map<String, Object> cancelBody(String orderId, String status, boolean refundInitiated) {
        Map<String, Object> body = new HashMap<>();
        body.put("orderId", orderId);
        body.put("status", status);
        body.put("refundInitiated", refundInitiated);
        return body;
    }

    private ResponseEntity<Map<String, Object>> cancelConflict(String orderId, String status) {
        Map<String, Object> body = cancelBody(orderId, status, false);
        body.put("error", "Only CONFIRMED orders can be cancelled; order is " + status);
        return ResponseEntity.status(409).body(body);
    }

    private ResponseEntity<Map<String, Object>> badRequest(String message) {
        Map<String, Object> body = new HashMap<>();
        body.put("error", message);
        return ResponseEntity.badRequest().body(body);
    }

    @PutMapping("/{orderId}/shipping-address")
    public ResponseEntity<Map<String, Object>> updateShippingAddress(
            @PathVariable String orderId,
            @RequestBody(required = false) Map<String, Object> request) {
        request = RequestBodies.orEmpty(request);
        return ResponseEntity.ok(Map.of("orderId", orderId, "addressUpdated", true));
    }

    @PostMapping("/{orderId}/return")
    public ResponseEntity<Map<String, Object>> initiateReturn(
            @PathVariable String orderId,
            @RequestBody(required = false) Map<String, Object> request) {
        request = RequestBodies.orEmpty(request);
        return ResponseEntity.ok(Map.of(
                "returnId",    UUID.randomUUID().toString(),
                "orderId",     orderId,
                "status",      "RETURN_INITIATED",
                "returnLabel", "https://returns.example.com/label/RL001"
        ));
    }

    @GetMapping("/{orderId}/tracking")
    public ResponseEntity<Map<String, Object>> getTracking(@PathVariable String orderId) {
        return salesOrderDao.findByOrderRef(orderId).map(o -> {
            Map<String, Object> body = new java.util.HashMap<>();
            body.put("orderId",           orderId);
            body.put("status",            o.getStatus());
            body.put("carrier",           "FedEx");
            body.put("trackingNumber",    "TRK" + orderId.replace("-", "").substring(3));
            body.put("estimatedDelivery", o.getCreatedDate() != null ? o.getCreatedDate().plusDays(3).toString() : "N/A");
            return ResponseEntity.<Map<String, Object>>ok(body);
        }).orElse(ResponseEntity.notFound().build());
    }

    @PostMapping("/{orderId}/apply-coupon")
    public ResponseEntity<Map<String, Object>> applyCoupon(
            @PathVariable String orderId,
            @RequestBody(required = false) Map<String, Object> request) {
        request = RequestBodies.orEmpty(request);
        return ResponseEntity.ok(Map.of("orderId", orderId, "discount", 10.00, "newTotal", 49.98));
    }

    @GetMapping("/{orderId}/invoice")
    public ResponseEntity<Map<String, Object>> getInvoice(@PathVariable String orderId) {
        return ResponseEntity.ok(Map.of(
                "orderId",      orderId,
                "invoiceUrl",   "https://invoices.example.com/INV-" + orderId + ".pdf",
                "generatedAt",  java.time.Instant.now().toString()
        ));
    }

    @PostMapping("/{orderId}/reorder")
    public ResponseEntity<Map<String, Object>> reorder(@PathVariable String orderId) {
        return ResponseEntity.status(201).body(Map.of(
                "newOrderId",        UUID.randomUUID().toString(),
                "clonedFromOrderId", orderId,
                "status",            "PENDING"
        ));
    }

    // ── Helper ─────────────────────────────────────────────────────────────────

    private Map<String, Object> toMap(SalesOrder o) {
        Map<String, Object> m = new HashMap<>();
        m.put("orderId",     o.getOrderRef());
        m.put("customerId", o.getCustomerId());
        m.put("productId",  o.getProductId());
        m.put("quantity",   o.getQuantity());
        m.put("unitPrice",  o.getUnitPrice());
        m.put("total",      o.getTotalAmount());
        m.put("status",     o.getStatus());
        m.put("createdDate",o.getCreatedDate() != null ? o.getCreatedDate().toString() : null);
        return m;
    }
}
