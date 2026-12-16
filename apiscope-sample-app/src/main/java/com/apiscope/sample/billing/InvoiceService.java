package com.apiscope.sample.billing;

import com.apiscope.sample.common.ConflictException;
import com.apiscope.sample.common.ResourceNotFoundException;
import com.apiscope.sample.config.SampleAppConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Billing business logic — the service layer between controllers and
 * repositories. Transactions, caching, idempotency and event publication
 * live here, not in the controller, exactly as in a real layered service.
 */
@Service
public class InvoiceService {

    private static final Logger log = LoggerFactory.getLogger(InvoiceService.class);
    private static final Set<String> ALLOWED_ATTACHMENT_EXTENSIONS =
            Set.of("pdf", "png", "jpg", "jpeg", "txt");

    private final InvoiceRepository invoiceRepository;
    private final RefundRepository refundRepository;
    private final BillingMapper mapper;
    private final ApplicationEventPublisher eventPublisher;

    public InvoiceService(InvoiceRepository invoiceRepository,
                          RefundRepository refundRepository,
                          BillingMapper mapper,
                          ApplicationEventPublisher eventPublisher) {
        this.invoiceRepository = invoiceRepository;
        this.refundRepository = refundRepository;
        this.mapper = mapper;
        this.eventPublisher = eventPublisher;
    }

    /** Result of a create call; {@code replayed} marks an idempotent replay. */
    public record CreatedInvoice(InvoiceResponse invoice, boolean replayed) {
    }

    /**
     * Creates an invoice. When the caller sends an {@code Idempotency-Key}
     * header, a retry with the same key returns the original invoice
     * instead of creating a duplicate — safe retries are a core
     * service-to-service technique.
     */
    @Transactional
    public CreatedInvoice createInvoice(CreateInvoiceRequest request, String idempotencyKey) {
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            var existing = invoiceRepository.findByIdempotencyKey(idempotencyKey.trim());
            if (existing.isPresent()) {
                log.info("Idempotent replay for key {} -> invoice {}",
                        idempotencyKey, existing.get().getInvoiceNumber());
                return new CreatedInvoice(mapper.toResponse(existing.get()), true);
            }
        }
        String invoiceNumber = "INV-" + UUID.randomUUID().toString()
                .substring(0, 8).toUpperCase();
        Invoice saved = invoiceRepository.save(mapper.toInvoice(request, invoiceNumber,
                idempotencyKey == null || idempotencyKey.isBlank()
                        ? null : idempotencyKey.trim()));
        eventPublisher.publishEvent(new InvoiceCreatedEvent(
                saved.getId(), saved.getInvoiceNumber(), saved.getCustomerEmail(),
                saved.getAmount(), saved.getCurrency(), Instant.now()));
        return new CreatedInvoice(mapper.toResponse(saved), false);
    }

    /** Cached read: repeated gets of the same invoice skip the database. */
    @Cacheable(value = SampleAppConfig.INVOICES_CACHE, key = "#id")
    @Transactional(readOnly = true)
    public InvoiceResponse getInvoice(Long id) {
        return mapper.toResponse(findInvoice(id));
    }

    @Transactional(readOnly = true)
    public Page<InvoiceResponse> listInvoices(InvoiceStatus status, String customerEmail,
                                              Pageable pageable) {
        return invoiceRepository.search(status, customerEmail, pageable)
                .map(mapper::toResponse);
    }

    /**
     * Issues a refund, updating the invoice's refunded total and status.
     * Refunding more than the remaining balance is a 409 conflict.
     * Evicts the cached invoice so the next read is fresh.
     */
    @CacheEvict(value = SampleAppConfig.INVOICES_CACHE, key = "#invoiceId")
    @Transactional
    public RefundResponse issueRefund(Long invoiceId, CreateRefundRequest request) {
        Invoice invoice = findInvoice(invoiceId);
        BigDecimal refundable = invoice.getAmount().subtract(invoice.getRefundedAmount());
        if (request.amount().compareTo(refundable) > 0) {
            throw new ConflictException("Refund amount " + request.amount()
                    + " exceeds refundable balance " + refundable
                    + " for invoice " + invoice.getInvoiceNumber());
        }
        Refund refund = new Refund();
        refund.setInvoice(invoice);
        refund.setAmount(request.amount());
        refund.setReason(request.reason().trim());
        Refund saved = refundRepository.save(refund);

        BigDecimal newRefunded = invoice.getRefundedAmount().add(request.amount());
        invoice.setRefundedAmount(newRefunded);
        invoice.setStatus(newRefunded.compareTo(invoice.getAmount()) >= 0
                ? InvoiceStatus.REFUNDED : InvoiceStatus.PARTIALLY_REFUNDED);
        invoiceRepository.save(invoice);
        return mapper.toResponse(saved);
    }

    @Transactional(readOnly = true)
    public List<RefundResponse> listRefunds(Long invoiceId) {
        findInvoice(invoiceId);
        return refundRepository.findByInvoiceIdOrderByCreatedAtDesc(invoiceId).stream()
                .map(mapper::toResponse)
                .toList();
    }

    /**
     * Stores attachment metadata for an uploaded file (the demo keeps
     * metadata only; a real service would stream the bytes to object
     * storage). Validates presence and file type; size is capped by the
     * multipart configuration.
     */
    @CacheEvict(value = SampleAppConfig.INVOICES_CACHE, key = "#invoiceId")
    @Transactional
    public AttachmentResponse attachFile(Long invoiceId, MultipartFile file) {
        Invoice invoice = findInvoice(invoiceId);
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Attachment file must not be empty");
        }
        String fileName = file.getOriginalFilename() == null
                ? "attachment" : file.getOriginalFilename();
        String extension = fileName.contains(".")
                ? fileName.substring(fileName.lastIndexOf('.') + 1).toLowerCase() : "";
        if (!ALLOWED_ATTACHMENT_EXTENSIONS.contains(extension)) {
            throw new IllegalArgumentException("Unsupported attachment type '." + extension
                    + "'; allowed: " + ALLOWED_ATTACHMENT_EXTENSIONS);
        }
        invoice.setAttachmentName(fileName);
        invoice.setAttachmentSize(file.getSize());
        invoice.setAttachmentContentType(file.getContentType());
        invoiceRepository.save(invoice);
        return new AttachmentResponse(invoice.getId(), invoice.getInvoiceNumber(),
                fileName, file.getSize(), file.getContentType());
    }

    private Invoice findInvoice(Long id) {
        return invoiceRepository.findById(id).orElseThrow(() ->
                new ResourceNotFoundException("Invoice " + id + " not found"));
    }
}
