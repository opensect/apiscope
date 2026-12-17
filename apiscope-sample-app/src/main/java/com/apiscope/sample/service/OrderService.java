package com.apiscope.sample.service;

import com.apiscope.sample.entity.Product;
import com.apiscope.sample.entity.SalesOrder;
import com.apiscope.sample.repository.dao.ProductCatalogDao;
import com.apiscope.sample.repository.dao.SalesOrderDao;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

/**
 * Order service — orchestrates the full order placement workflow.
 * This is the primary SERVICE that the Flow Tracer will show at the top of the
 * execution diagram, with InventoryService and PaymentService nested beneath it.
 *
 * <p>Call chain visible in Flow Tracer:
 * <pre>
 * CONTROLLER  OrderFlowController.checkout()
 *   SERVICE   OrderService.validateOrder()
 *   SERVICE   InventoryService.checkAvailability()
 *     REPO    InventoryRepository.findStockByProductId()
 *   SERVICE   InventoryService.reserveInventory()
 *     REPO    InventoryRepository.reserveStock()
 *   SERVICE   PaymentService.validatePayment()
 *     REPO    PaymentRepository.validatePaymentMethod()
 *   SERVICE   PaymentService.authorisePayment()
 *     REPO    PaymentRepository.createPaymentRecord()
 *   SERVICE   OrderService.confirmOrder()
 * </pre>
 */
@Service
public class OrderService {

    private final InventoryService inventoryService;
    private final PaymentService   paymentService;
    private final SalesOrderDao    salesOrderDao;
    private final ProductCatalogDao productCatalogDao;

    public OrderService(InventoryService inventoryService, PaymentService paymentService,
                        SalesOrderDao salesOrderDao, ProductCatalogDao productCatalogDao) {
        this.inventoryService   = inventoryService;
        this.paymentService     = paymentService;
        this.salesOrderDao      = salesOrderDao;
        this.productCatalogDao  = productCatalogDao;
    }

    /**
     * Validate the incoming order request — checks required fields.
     *
     * @param request the raw order request map
     * @return sanitised order details
     * @throws IllegalArgumentException if required fields are missing
     */
    public Map<String, Object> validateOrder(Map<String, Object> request) {
        if (request == null) {
            throw new IllegalArgumentException("request body is required");
        }
        String productId       = requireString(request, "productId");
        String paymentMethodId = requireString(request, "paymentMethodId");
        int    quantity        = parseQuantity(request);

        // Price always comes from the product record — any client-supplied
        // unitPrice is ignored, so callers cannot set their own price.
        Product product = productCatalogDao.findBySku(productId)
                .orElseThrow(() -> new IllegalArgumentException("Product not found: " + productId));
        if (!"ACTIVE".equals(product.getStatus())) {
            throw new IllegalStateException("Product " + productId + " is not purchasable (status="
                    + product.getStatus() + ")");
        }
        Double price = product.getPrice();
        if (price == null || !Double.isFinite(price) || price < 0) {
            throw new IllegalStateException("Product " + productId + " has no valid price");
        }
        double total = quantity * price;
        if (!Double.isFinite(total)) {
            throw new IllegalArgumentException("order total is out of range");
        }

        return Map.of(
                "productId",       productId,
                "quantity",        quantity,
                "unitPrice",       price,
                "total",           total,
                "paymentMethodId", paymentMethodId
        );
    }

    /** Required non-blank string field; wrong JSON types are rejected, not cast. */
    private String requireString(Map<String, Object> request, String field) {
        Object value = request.get(field);
        if (!(value instanceof String s) || s.isBlank()) {
            throw new IllegalArgumentException(field + " is required and must be a non-blank string");
        }
        return s;
    }

    /**
     * Quantity defaults to 1 only when the field is absent. A present value
     * must be a positive whole number that fits in an int — fractional,
     * zero, negative, non-numeric, null, and overflowing values are rejected
     * instead of being truncated or wrapped.
     */
    private int parseQuantity(Map<String, Object> request) {
        if (!request.containsKey("quantity")) {
            return 1;
        }
        Object value = request.get("quantity");
        if (!(value instanceof Number n)) {
            throw new IllegalArgumentException("quantity must be a positive whole number");
        }
        double d = n.doubleValue();
        if (!Double.isFinite(d) || d != Math.rint(d) || d < 1 || d > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("quantity must be a positive whole number");
        }
        return (int) d;
    }

    /**
     * Full checkout pipeline — orchestrates inventory, payment, and order creation.
     *
     * <p>The whole pipeline runs in one transaction (this method is called
     * from the controller through the Spring proxy, so {@code @Transactional}
     * applies; the nested repository transactions join it). If payment or
     * order persistence fails, the stock reservation rolls back with it —
     * no lost stock and no orphan payment row. Payment is simulated/DB-only
     * here, so holding the transaction across its short sleep is acceptable
     * for this demo; a real external gateway call should not run inside a
     * database transaction.
     *
     * @param request the order placement request
     * @return the confirmed order with payment and reservation details
     */
    @Transactional
    public Map<String, Object> checkout(Map<String, Object> request) {
        // Step 1 — validate
        Map<String, Object> validated = validateOrder(request);

        String productId       = (String) validated.get("productId");
        String paymentMethodId = (String) validated.get("paymentMethodId");
        int    quantity        = (int)    validated.get("quantity");
        double total           = (double) validated.get("total");
        String orderId         = "ORD-" + UUID.randomUUID().toString()
                .replace("-", "").substring(0, 12).toUpperCase();

        // Step 2 — check &amp; reserve inventory
        inventoryService.checkAvailability(productId, quantity);
        Map<String, Object> reservation = inventoryService.reserveInventory(productId, quantity);

        // Step 3 — validate &amp; authorise payment
        paymentService.validatePayment(paymentMethodId);
        Map<String, Object> payment = paymentService.authorisePayment(orderId, total, paymentMethodId);

        // Step 4 — confirm
        return confirmOrder(orderId, validated, reservation, payment);
    }

    /**
     * Finalise and persist the order after successful payment authorisation.
     *
     * @param orderId     the generated order ID
     * @param orderDetails validated order line items
     * @param reservation  inventory reservation confirmation
     * @param payment      payment authorisation result
     * @return complete confirmed order record
     */
    public Map<String, Object> confirmOrder(
            String orderId,
            Map<String, Object> orderDetails,
            Map<String, Object> reservation,
            Map<String, Object> payment) {

        // Resolve product ID from SKU for the FK column
        String productSku = (String) orderDetails.get("productId");
        Long   productId  = productCatalogDao.findBySku(productSku)
                .map(p -> p.getId()).orElse(null);

        // Persist the confirmed order to the database
        SalesOrder order = new SalesOrder();
        order.setOrderRef(orderId);
        order.setProductId(productId);
        order.setQuantity((Integer) orderDetails.get("quantity"));
        order.setUnitPrice((Double) orderDetails.get("unitPrice"));
        order.setTotalAmount((Double) orderDetails.get("total"));
        order.setStatus("CONFIRMED");
        order.setCreatedDate(LocalDate.now());
        salesOrderDao.save(order);

        return Map.of(
                "orderId",           orderId,
                "status",            "CONFIRMED",
                "productId",         productSku,
                "quantity",          orderDetails.get("quantity"),
                "total",             orderDetails.get("total"),
                "paymentId",         payment.get("paymentId"),
                "authCode",          payment.get("authCode"),
                "reservationToken",  reservation.get("reservationToken"),
                "estimatedDelivery", LocalDate.now().plusDays(3).toString()
        );
    }
}
