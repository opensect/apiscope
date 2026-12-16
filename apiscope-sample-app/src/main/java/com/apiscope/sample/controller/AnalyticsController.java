package com.apiscope.sample.controller;

import com.apiscope.sample.repository.dao.CustomerRecordDao;
import com.apiscope.sample.repository.dao.PaymentRecordDao;
import com.apiscope.sample.repository.dao.ProductCatalogDao;
import com.apiscope.sample.repository.dao.SalesOrderDao;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Reporting &amp; Analytics API — dashboards, KPIs, exports, and scheduled reports.
 * Key endpoints are backed by real H2 database queries via JPA DAOs.
 */
@RestController
@RequestMapping("/api/v1/analytics")
public class AnalyticsController {

    private final SalesOrderDao     salesOrderDao;
    private final CustomerRecordDao customerRecordDao;
    private final ProductCatalogDao productCatalogDao;
    private final PaymentRecordDao  paymentRecordDao;

    public AnalyticsController(SalesOrderDao salesOrderDao, CustomerRecordDao customerRecordDao,
                               ProductCatalogDao productCatalogDao, PaymentRecordDao paymentRecordDao) {
        this.salesOrderDao     = salesOrderDao;
        this.customerRecordDao = customerRecordDao;
        this.productCatalogDao = productCatalogDao;
        this.paymentRecordDao  = paymentRecordDao;
    }

    /** Real revenue query: SUM(total_amount) between date range, with DAY/WEEK/MONTH series breakdown. */
    @GetMapping("/revenue")
    public ResponseEntity<Map<String, Object>> getRevenue(
            @RequestParam(required = false) String fromDate,
            @RequestParam(required = false) String toDate,
            @RequestParam(defaultValue = "DAY") String groupBy,
            @RequestParam(defaultValue = "USD") String currency) {

        if (fromDate == null || fromDate.isBlank() || toDate == null || toDate.isBlank()) {
            return badRequest("fromDate and toDate are required (yyyy-MM-dd)");
        }
        String grouping = groupBy == null ? "" : groupBy.trim().toUpperCase();
        if (!grouping.equals("DAY") && !grouping.equals("WEEK") && !grouping.equals("MONTH")) {
            return badRequest("groupBy must be DAY, WEEK or MONTH");
        }
        // Orders carry no currency and there are no FX rates, so only USD can
        // be reported honestly instead of echoing an unconverted label.
        if (currency == null || !"USD".equalsIgnoreCase(currency.trim())) {
            return badRequest("currency must be USD; other currencies are not supported");
        }
        LocalDate from;
        LocalDate to;
        try {
            from = parseDate(fromDate, null);
            to   = parseDate(toDate, null);
        } catch (IllegalArgumentException e) {
            return badRequest(e.getMessage());
        }
        if (from.isAfter(to)) {
            return badRequest("fromDate must not be after toDate");
        }
        double totalRevenue = salesOrderDao.sumRevenueBetween(from, to);

        List<Map<String, Object>> series = bucketSeries(
                salesOrderDao.dailyRevenueSeries(from, to), grouping);

        return ResponseEntity.ok(Map.of(
                "totalRevenue", totalRevenue,
                "currency",     "USD",
                "groupBy",      grouping,
                "from",         from.toString(),
                "to",           to.toString(),
                "series",       series
        ));
    }

    /**
     * Bucket daily [day, revenue, orderCount] rows by DAY, ISO week
     * (bucket date = Monday of that week) or calendar month (bucket date =
     * first of the month), summing revenue and order counts.
     */
    private List<Map<String, Object>> bucketSeries(List<Object[]> dailyRows, String grouping) {
        Map<LocalDate, double[]> revenueByBucket = new TreeMap<>();
        Map<LocalDate, long[]>   countByBucket   = new TreeMap<>();
        for (Object[] row : dailyRows) {
            if (row[0] == null) {
                continue;
            }
            LocalDate day = LocalDate.parse(row[0].toString());
            LocalDate bucket;
            if ("WEEK".equals(grouping)) {
                bucket = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            } else if ("MONTH".equals(grouping)) {
                bucket = day.withDayOfMonth(1);
            } else {
                bucket = day;
            }
            double revenue = row[1] instanceof Number n ? n.doubleValue() : 0.0;
            long   count   = row[2] instanceof Number n ? n.longValue() : 0L;
            revenueByBucket.computeIfAbsent(bucket, k -> new double[1])[0] += revenue;
            countByBucket.computeIfAbsent(bucket, k -> new long[1])[0] += count;
        }
        List<Map<String, Object>> series = new ArrayList<>();
        for (Map.Entry<LocalDate, double[]> entry : revenueByBucket.entrySet()) {
            Map<String, Object> point = new HashMap<>();
            point.put("date",       entry.getKey().toString());
            point.put("revenue",    entry.getValue()[0]);
            point.put("orderCount", countByBucket.get(entry.getKey())[0]);
            series.add(point);
        }
        return series;
    }

    /**
     * Real top-sellers query: products ranked by total units sold.
     * Category and date filters are applied in SQL before LIMIT, so the
     * result is the top sellers within that category/period — not the
     * global top list filtered afterwards. Absent dates mean all time.
     */
    @GetMapping("/products/top-selling")
    public ResponseEntity<Map<String, Object>> getTopSellingProducts(
            @RequestParam(required = false) String fromDate,
            @RequestParam(required = false) String toDate,
            @RequestParam(defaultValue = "10") int limit,
            @RequestParam(required = false) String category) {

        if (limit < 1) {
            return badRequest("limit must be >= 1");
        }
        LocalDate from;
        LocalDate to;
        try {
            from = parseDate(fromDate, LocalDate.of(1900, 1, 1));
            to   = parseDate(toDate,   LocalDate.of(9999, 12, 31));
        } catch (IllegalArgumentException e) {
            return badRequest(e.getMessage());
        }
        if (from.isAfter(to)) {
            return badRequest("fromDate must not be after toDate");
        }
        String categoryFilter = category == null ? "" : category.trim();

        List<Map<String, Object>> products = new ArrayList<>();
        for (Object[] row : productCatalogDao.findTopSellingProducts(categoryFilter, from, to, limit)) {
            Map<String, Object> p = new HashMap<>();
            p.put("sku",       row[0]);
            p.put("name",      row[1]);
            p.put("category",  row[2]);
            p.put("totalSold", row[3]);
            products.add(p);
        }

        return ResponseEntity.ok(Map.of("products", products, "period",
                Map.of("from", from.toString(), "to", to.toString())));
    }

    /** Real customer metrics: new registrations, active customers, churn proxy. */
    @GetMapping("/customers/metrics")
    public ResponseEntity<Map<String, Object>> getCustomerMetrics(
            @RequestParam(required = false) String fromDate,
            @RequestParam(required = false) String toDate,
            @RequestParam(required = false) String segment) {

        // Customers have no segment column, so a segment filter cannot be
        // honoured — say so instead of silently ignoring it.
        if (segment != null && !segment.isBlank()) {
            return badRequest("segment filtering is not supported");
        }
        LocalDate from;
        LocalDate to;
        try {
            from = parseDate(fromDate, LocalDate.now().minusDays(30));
            to   = parseDate(toDate,   LocalDate.now());
        } catch (IllegalArgumentException e) {
            return badRequest(e.getMessage());
        }
        if (from.isAfter(to)) {
            return badRequest("fromDate must not be after toDate");
        }
        long newCustomers    = customerRecordDao.countByCreatedDateBetween(from, to);
        long totalCustomers  = customerRecordDao.count();
        long activeCustomers = customerRecordDao.countActiveCustomers();
        long churned         = totalCustomers - activeCustomers;

        return ResponseEntity.ok(Map.of(
                "newCustomers",    newCustomers,
                "totalCustomers",  totalCustomers,
                "activeCustomers", activeCustomers,
                "churned",         churned,
                "period",          Map.of("from", from.toString(), "to", to.toString())
        ));
    }

    /** Real fulfilment metrics derived from order status counts. */
    @GetMapping("/fulfilment/metrics")
    public ResponseEntity<Map<String, Object>> getFulfilmentMetrics(
            @RequestParam(required = false) String fromDate,
            @RequestParam(required = false) String toDate,
            @RequestParam(required = false) String warehouseId) {

        LocalDate from;
        LocalDate to;
        try {
            from = parseDate(fromDate, LocalDate.of(1900, 1, 1));
            to   = parseDate(toDate,   LocalDate.of(9999, 12, 31));
        } catch (IllegalArgumentException e) {
            return badRequest(e.getMessage());
        }
        if (from.isAfter(to)) {
            return badRequest("fromDate must not be after toDate");
        }
        // Date and warehouse filters are applied in the query, not ignored.
        List<Object[]> statusCounts = (warehouseId != null && !warehouseId.isBlank())
                ? salesOrderDao.countByStatusGroupByWarehouse(warehouseId.trim(), from, to)
                : salesOrderDao.countByStatusGroupBetween(from, to);
        long total      = 0;
        long delivered  = 0;
        long cancelled  = 0;
        for (Object[] row : statusCounts) {
            long cnt = ((Number) row[1]).longValue();
            total += cnt;
            if ("DELIVERED".equals(row[0])) delivered = cnt;
            if ("CANCELLED".equals(row[0])) cancelled = cnt;
        }
        // There is no delivered-date column, so a true on-time rate cannot be
        // computed. Report an honestly named delivery rate: delivered as a
        // share of non-cancelled orders. (Renamed from onTimeDeliveryRate;
        // the UI does not consume this field — it only renders API responses
        // generically in the try-it explorer.)
        long nonCancelled = total - cancelled;
        double deliveryRate = nonCancelled > 0
                ? Math.round(((double) delivered / nonCancelled) * 1000.0) / 10.0 : 0.0;

        return ResponseEntity.ok(Map.of(
                "ordersProcessed",       total,
                "deliveredOrders",       delivered,
                "deliveryRate",          deliveryRate + "%",
                "statusBreakdown",       buildStatusMap(statusCounts)
        ));
    }

    /** Real KPI dashboard: live counts from the database. */
    @GetMapping("/dashboard/kpis")
    public ResponseEntity<Map<String, Object>> getDashboardKpis() {
        long   ordersToday   = salesOrderDao.countOrdersToday(LocalDate.now());
        double revenueToday  = salesOrderDao.sumRevenueBetween(LocalDate.now(), LocalDate.now());
        long   totalProducts = productCatalogDao.count();
        long   lowStock      = productCatalogDao.findByStockQuantityLessThan(20).size();
        long   pendingRefunds = paymentRecordDao.countPendingRefunds();
        long   totalCustomers = customerRecordDao.count();

        return ResponseEntity.ok(Map.of(
                "ordersToday",    ordersToday,
                "revenueToday",   revenueToday,
                "totalProducts",  totalProducts,
                "totalCustomers", totalCustomers,
                "lowStockAlerts", lowStock,
                "pendingRefunds", pendingRefunds,
                "asOf",           java.time.Instant.now().toString()
        ));
    }

    @PostMapping("/reports/export")
    public ResponseEntity<Map<String, Object>> exportReport(@RequestBody Map<String, Object> request) {
        return ResponseEntity.ok(Map.of(
                "exportId",                UUID.randomUUID().toString(),
                "status",                  "PROCESSING",
                "format",                  request.getOrDefault("format", "CSV"),
                "downloadUrlAvailableIn",  "30 seconds"
        ));
    }

    @GetMapping("/reports/export/{exportId}/download")
    public ResponseEntity<Map<String, Object>> downloadExport(@PathVariable String exportId) {
        return ResponseEntity.ok(Map.of(
                "exportId",    exportId,
                "downloadUrl", "https://exports.example.com/" + exportId + ".csv",
                "expiresAt",   "2026-05-12T16:00:00Z"
        ));
    }

    @PostMapping("/reports/schedule")
    public ResponseEntity<Map<String, Object>> scheduleReport(@RequestBody Map<String, Object> request) {
        return ResponseEntity.status(201).body(Map.of(
                "scheduleId", UUID.randomUUID().toString(),
                "reportType", request.getOrDefault("reportType", ""),
                "schedule", request.getOrDefault("schedule", "WEEKLY"),
                "nextRun", "2026-05-06T06:00:00Z"
        ));
    }

    @GetMapping("/customers/cohort-retention")
    public ResponseEntity<Map<String, Object>> getCohortRetention(
            @RequestParam(defaultValue = "2026-01") String cohortMonth,
            @RequestParam(defaultValue = "6") int periods) {
        return ResponseEntity.ok(Map.of(
                "cohortMonth", cohortMonth,
                "retentionByPeriod", List.of()
        ));
    }

    @GetMapping("/payments/failure-analysis")
    public ResponseEntity<Map<String, Object>> getPaymentFailureAnalysis(
            @RequestParam(required = false) String fromDate,
            @RequestParam(required = false) String toDate) {
        long refunded = paymentRecordDao.countPendingRefunds();
        return ResponseEntity.ok(Map.of(
                "totalRefunded", refunded,
                "topReasons", List.of(
                        Map.of("reason", "INSUFFICIENT_FUNDS", "count", 145),
                        Map.of("reason", "CARD_EXPIRED", "count", 88)
                )
        ));
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /**
     * Parse a yyyy-MM-dd date. Absent/blank returns {@code fallback};
     * a present but invalid value is an error, never a silent default.
     */
    private LocalDate parseDate(String value, LocalDate fallback) {
        if (value == null || value.isBlank()) return fallback;
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(
                    "Invalid date '" + value + "': expected yyyy-MM-dd");
        }
    }

    private ResponseEntity<Map<String, Object>> badRequest(String message) {
        Map<String, Object> body = new HashMap<>();
        body.put("error", message);
        return ResponseEntity.badRequest().body(body);
    }

    private Map<String, Object> buildStatusMap(List<Object[]> rows) {
        Map<String, Object> m = new HashMap<>();
        for (Object[] row : rows) m.put((String) row[0], row[1]);
        return m;
    }
}
