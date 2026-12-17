package com.apiscope.sample.billing;

import com.apiscope.sample.common.ConflictException;
import com.apiscope.sample.common.ResourceNotFoundException;
import com.apiscope.sample.config.SampleAppConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Currency;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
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

    /** Longest accepted Idempotency-Key (matches the database column). */
    static final int MAX_IDEMPOTENCY_KEY_LENGTH = 255;

    /** Sort properties clients may use; anything else is a 400, and
     *  internal fields (idempotency key/fingerprint, version) are not
     *  sortable — sorting by them would leak their ordering. */
    private static final Set<String> SORTABLE_FIELDS = Set.of(
            "id", "invoiceNumber", "customerName", "customerEmail", "amount",
            "currency", "status", "issuedAt", "dueDate");

    /** Attachment extension -> the content types accepted for it. */
    private static final Map<String, Set<String>> ALLOWED_ATTACHMENT_TYPES = Map.of(
            "pdf", Set.of("application/pdf"),
            "png", Set.of("image/png"),
            "jpg", Set.of("image/jpeg"),
            "jpeg", Set.of("image/jpeg"),
            "txt", Set.of("text/plain"));

    private final InvoiceRepository invoiceRepository;
    private final RefundRepository refundRepository;
    private final BillingMapper mapper;
    private final ApplicationEventPublisher eventPublisher;
    private final CacheManager cacheManager;
    private final TransactionTemplate insertTransaction;

    public InvoiceService(InvoiceRepository invoiceRepository,
                          RefundRepository refundRepository,
                          BillingMapper mapper,
                          ApplicationEventPublisher eventPublisher,
                          CacheManager cacheManager,
                          PlatformTransactionManager transactionManager) {
        this.invoiceRepository = invoiceRepository;
        this.refundRepository = refundRepository;
        this.mapper = mapper;
        this.eventPublisher = eventPublisher;
        this.cacheManager = cacheManager;
        this.insertTransaction = new TransactionTemplate(transactionManager);
    }

    /** Result of a create call; {@code replayed} marks an idempotent replay. */
    public record CreatedInvoice(InvoiceResponse invoice, boolean replayed) {
    }

    /**
     * Creates an invoice. When the caller sends an {@code Idempotency-Key}
     * header, a retry with the same key <em>and the same payload</em>
     * returns the original invoice instead of creating a duplicate — safe
     * retries are a core service-to-service technique. The same key with a
     * different payload is a 409: silently returning an invoice for a
     * different amount/customer would be a billing bug, not idempotency.
     */
    public CreatedInvoice createInvoice(CreateInvoiceRequest request, String idempotencyKey) {
        requireValidCurrency(request.currency());
        String key = normaliseIdempotencyKey(idempotencyKey);
        String fingerprint = key == null ? null : fingerprint(request);

        if (key != null) {
            var existing = invoiceRepository.findByIdempotencyKey(key);
            if (existing.isPresent()) {
                return replay(existing.get(), fingerprint, key);
            }
        }
        // 12 hex chars (48 bits): the old 8-char suffix collided often
        // enough to surface as duplicate-key 500s at demo scale.
        String invoiceNumber = "INV-" + UUID.randomUUID().toString()
                .replace("-", "").substring(0, 12).toUpperCase();
        Invoice invoice = mapper.toInvoice(request, invoiceNumber, key);
        invoice.setIdempotencyFingerprint(fingerprint);
        Invoice saved;
        try {
            // The insert runs in its own transaction: if a concurrent
            // request with the same key commits first, the unique-key
            // violation rolls back only this insert, and the re-read below
            // can still see the winner. (Catching the violation inside the
            // same transaction would leave it doomed to roll back.)
            saved = insertTransaction.execute(status -> {
                Invoice persisted = invoiceRepository.saveAndFlush(invoice);
                // The listener is @TransactionalEventListener(AFTER_COMMIT),
                // so a rolled-back create never sends a receipt notification.
                eventPublisher.publishEvent(new InvoiceCreatedEvent(
                        persisted.getId(), persisted.getInvoiceNumber(),
                        persisted.getCustomerEmail(), persisted.getAmount(),
                        persisted.getCurrency(), Instant.now()));
                return persisted;
            });
        } catch (DataIntegrityViolationException ex) {
            // Lost a race: another request with the same key committed
            // first. Re-read and treat this call as its replay (or a
            // payload conflict) instead of failing with a 500.
            if (key == null) {
                throw ex;
            }
            Invoice winner = invoiceRepository.findByIdempotencyKey(key)
                    .orElseThrow(() -> ex);
            return replay(winner, fingerprint, key);
        }
        return new CreatedInvoice(mapper.toResponse(saved), false);
    }

    private CreatedInvoice replay(Invoice existing, String fingerprint, String key) {
        String stored = existing.getIdempotencyFingerprint();
        if (stored != null && !stored.equals(fingerprint)) {
            throw new ConflictException("Idempotency-Key '" + key
                    + "' was already used with a different request payload. "
                    + "Use a new key for a new invoice.");
        }
        log.info("Idempotent replay for key {} -> invoice {}",
                key, existing.getInvoiceNumber());
        return new CreatedInvoice(mapper.toResponse(existing), true);
    }

    private String normaliseIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return null;
        }
        String key = idempotencyKey.trim();
        if (key.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
            throw new IllegalArgumentException("Idempotency-Key must be at most "
                    + MAX_IDEMPOTENCY_KEY_LENGTH + " characters");
        }
        return key;
    }

    /** Stable hash of the create payload, for replay payload comparison. */
    private String fingerprint(CreateInvoiceRequest request) {
        String canonical = String.join("|",
                request.customerName().trim(),
                request.customerEmail().trim().toLowerCase(),
                request.amount().stripTrailingZeros().toPlainString(),
                request.currency(),
                request.description() == null ? "" : request.description(),
                request.dueDate() == null ? "" : request.dueDate().toString());
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is not available", ex);
        }
    }

    /** The regex on the DTO checks shape; this checks it is a real ISO 4217 code. */
    private void requireValidCurrency(String currency) {
        try {
            Currency.getInstance(currency);
        } catch (IllegalArgumentException | NullPointerException ex) {
            throw new IllegalArgumentException(
                    "currency '" + currency + "' is not a valid ISO 4217 code, e.g. INR");
        }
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
        return invoiceRepository.search(status, customerEmail, validatedPageable(pageable))
                .map(mapper::toResponse);
    }

    /** Reject sort properties outside the allowlist with a clear 400. */
    private Pageable validatedPageable(Pageable pageable) {
        for (Sort.Order order : pageable.getSort()) {
            if (!SORTABLE_FIELDS.contains(order.getProperty())) {
                throw new IllegalArgumentException("Cannot sort invoices by '"
                        + order.getProperty() + "'. Sortable fields: "
                        + String.join(", ", SORTABLE_FIELDS.stream().sorted().toList()));
            }
        }
        return PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(),
                pageable.getSort());
    }

    /**
     * Issues a refund, updating the invoice's refunded total and status.
     * Refunding more than the remaining balance is a 409 conflict.
     * The cached invoice is evicted after commit, so a rolled-back refund
     * never leaves the cache missing an entry it should still have (and a
     * committed one never leaves a stale entry behind).
     */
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
        evictInvoiceAfterCommit(invoiceId);
        return mapper.toResponse(saved);
    }

    @Transactional(readOnly = true)
    public List<RefundResponse> listRefunds(Long invoiceId) {
        findInvoice(invoiceId);
        return refundRepository.findByInvoiceIdOrderByCreatedAtDesc(invoiceId).stream()
                .map(refund -> mapper.toResponse(refund))
                .toList();
    }

    /** One refund by id (the target of the refund Location header). */
    @Transactional(readOnly = true)
    public RefundResponse getRefund(Long invoiceId, Long refundId) {
        findInvoice(invoiceId);
        return refundRepository.findById(refundId)
                .filter(refund -> refund.getInvoice().getId().equals(invoiceId))
                .map(refund -> mapper.toResponse(refund))
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Refund " + refundId + " not found for invoice " + invoiceId));
    }

    /**
     * Stores attachment metadata for an uploaded file (the demo keeps
     * metadata only; a real service would stream the bytes to object
     * storage). The stored file name is sanitised (path separators and
     * control characters stripped — a client-supplied name must never be
     * trusted as a path), and the declared content type must match the
     * extension, so {@code evil.pdf} sent as {@code text/html} is rejected
     * instead of stored. Size is capped by the multipart configuration.
     */
    @Transactional
    public AttachmentResponse attachFile(Long invoiceId, MultipartFile file) {
        Invoice invoice = findInvoice(invoiceId);
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Attachment file must not be empty");
        }
        String fileName = sanitiseFileName(file.getOriginalFilename());
        String extension = fileName.contains(".")
                ? fileName.substring(fileName.lastIndexOf('.') + 1).toLowerCase() : "";
        Set<String> allowedTypes = ALLOWED_ATTACHMENT_TYPES.get(extension);
        if (allowedTypes == null) {
            throw new IllegalArgumentException("Unsupported attachment type '." + extension
                    + "'; allowed: " + ALLOWED_ATTACHMENT_TYPES.keySet());
        }
        String contentType = file.getContentType() == null ? ""
                : file.getContentType().split(";")[0].trim().toLowerCase();
        if (!allowedTypes.contains(contentType)) {
            throw new IllegalArgumentException("Attachment content type '" + contentType
                    + "' does not match the '." + extension + "' file type; expected "
                    + allowedTypes);
        }
        invoice.setAttachmentName(fileName);
        invoice.setAttachmentSize(file.getSize());
        invoice.setAttachmentContentType(contentType);
        invoiceRepository.save(invoice);
        evictInvoiceAfterCommit(invoiceId);
        return new AttachmentResponse(invoice.getId(), invoice.getInvoiceNumber(),
                fileName, file.getSize(), contentType);
    }

    /** Base name only, no separators/control chars, length-capped. */
    private String sanitiseFileName(String original) {
        String name = original == null || original.isBlank() ? "attachment" : original;
        name = name.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1);
        name = name.replaceAll("[\\p{Cntrl}]", "").trim();
        if (name.isBlank() || name.equals(".") || name.equals("..")) {
            name = "attachment";
        }
        return name.length() > 255 ? name.substring(name.length() - 255) : name;
    }

    /** Evict now when there is no transaction; after commit when there is. */
    private void evictInvoiceAfterCommit(Long invoiceId) {
        Cache cache = cacheManager.getCache(SampleAppConfig.INVOICES_CACHE);
        if (cache == null) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            cache.evict(invoiceId);
                        }
                    });
        } else {
            cache.evict(invoiceId);
        }
    }

    private Invoice findInvoice(Long id) {
        return invoiceRepository.findById(id).orElseThrow(() ->
                new ResourceNotFoundException("Invoice " + id + " not found"));
    }
}
