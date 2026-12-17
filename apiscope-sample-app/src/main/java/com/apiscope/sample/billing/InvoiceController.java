package com.apiscope.sample.billing;

import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.net.URI;
import java.util.List;

/**
 * Billing API — the downstream service area. In a real deployment this is
 * a separate microservice; here it lives in the same app so one instance
 * can call itself over HTTP, and a second instance of the same app plays
 * the downstream role unchanged (see README, "Running the Sample App").
 *
 * <p>Layered controller → service → repository, DTO records with Bean
 * Validation, pagination/sorting via {@link Pageable}, multipart upload,
 * and consistent errors via the global handler. The
 * {@code @PreAuthorize} on refunds only takes effect under the
 * {@code security-demo} profile (method security is enabled there); by
 * default the app is completely open, as before.</p>
 */
@RestController
@RequestMapping("/api/v1/billing")
public class InvoiceController {

    private final InvoiceService invoiceService;
    private final InvoiceNotificationListener notificationListener;

    public InvoiceController(InvoiceService invoiceService,
                             InvoiceNotificationListener notificationListener) {
        this.invoiceService = invoiceService;
        this.notificationListener = notificationListener;
    }

    /** Create an invoice. Send an Idempotency-Key header for safe retries. */
    @PostMapping("/invoices")
    public ResponseEntity<InvoiceResponse> createInvoice(
            @Valid @RequestBody CreateInvoiceRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestHeader(value = "X-Request-Id", required = false) String requestId) {
        InvoiceService.CreatedInvoice created =
                invoiceService.createInvoice(request, idempotencyKey);
        URI location = ServletUriComponentsBuilder.fromCurrentRequest()
                .path("/{id}").buildAndExpand(created.invoice().id()).toUri();
        ResponseEntity.BodyBuilder response = created.replayed()
                ? ResponseEntity.ok()
                : ResponseEntity.created(location);
        if (requestId != null) {
            response.header("X-Request-Id", requestId);
        }
        return response.body(created.invoice());
    }

    /** Get one invoice by id (served from the in-memory cache after first read). */
    @GetMapping("/invoices/{id}")
    public InvoiceResponse getInvoice(@PathVariable Long id) {
        return invoiceService.getInvoice(id);
    }

    /**
     * List invoices with pagination and sorting, e.g.
     * {@code ?page=0&size=10&sort=issuedAt,desc&status=ISSUED}.
     */
    @GetMapping("/invoices")
    public Page<InvoiceResponse> listInvoices(
            @RequestParam(required = false) InvoiceStatus status,
            @RequestParam(required = false) String customerEmail,
            @PageableDefault(size = 20, sort = "issuedAt", direction = Sort.Direction.DESC)
            Pageable pageable) {
        return invoiceService.listInvoices(status, customerEmail, pageable);
    }

    /** Issue a refund against an invoice (ADMIN only under security-demo). */
    @PreAuthorize("hasRole('ADMIN')")
    @PostMapping("/invoices/{id}/refunds")
    public ResponseEntity<RefundResponse> issueRefund(
            @PathVariable Long id,
            @Valid @RequestBody CreateRefundRequest request) {
        RefundResponse refund = invoiceService.issueRefund(id, request);
        URI location = ServletUriComponentsBuilder.fromCurrentRequest()
                .path("/{refundId}").buildAndExpand(refund.id()).toUri();
        return ResponseEntity.created(location).body(refund);
    }

    /** Get one refund (the target of the refund create Location header). */
    @GetMapping("/invoices/{id}/refunds/{refundId}")
    public RefundResponse getRefund(@PathVariable Long id,
                                    @PathVariable Long refundId) {
        return invoiceService.getRefund(id, refundId);
    }

    /** List refunds issued against an invoice, newest first. */
    @GetMapping("/invoices/{id}/refunds")
    public List<RefundResponse> listRefunds(@PathVariable Long id) {
        return invoiceService.listRefunds(id);
    }

    /** Upload an attachment (receipt PDF/image) for an invoice. */
    @PostMapping(value = "/invoices/{id}/attachment",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public AttachmentResponse uploadAttachment(@PathVariable Long id,
                                               @RequestParam("file") MultipartFile file) {
        return invoiceService.attachFile(id, file);
    }

    /** Recent async invoice notifications (receipts generated off-thread). */
    @GetMapping("/notifications/recent")
    public List<InvoiceNotificationListener.Notification> recentNotifications() {
        return notificationListener.recentNotifications();
    }
}
