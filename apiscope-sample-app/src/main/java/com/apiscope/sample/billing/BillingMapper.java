package com.apiscope.sample.billing;

import org.springframework.stereotype.Component;

/**
 * Manual entity ↔ DTO mapping. Hand-written on purpose: the mapping is
 * explicit, debuggable and dependency-free — many real projects prefer
 * this over a mapping framework for a handful of DTOs.
 */
@Component
public class BillingMapper {

    public Invoice toInvoice(CreateInvoiceRequest request, String invoiceNumber,
                             String idempotencyKey) {
        Invoice invoice = new Invoice();
        invoice.setInvoiceNumber(invoiceNumber);
        invoice.setCustomerName(request.customerName().trim());
        invoice.setCustomerEmail(request.customerEmail().trim().toLowerCase());
        invoice.setAmount(request.amount());
        invoice.setCurrency(request.currency());
        invoice.setDescription(request.description());
        invoice.setDueDate(request.dueDate());
        invoice.setIdempotencyKey(idempotencyKey);
        return invoice;
    }

    public InvoiceResponse toResponse(Invoice invoice) {
        return new InvoiceResponse(
                invoice.getId(),
                invoice.getInvoiceNumber(),
                invoice.getCustomerName(),
                invoice.getCustomerEmail(),
                invoice.getAmount(),
                invoice.getCurrency(),
                invoice.getDescription(),
                invoice.getStatus(),
                invoice.getRefundedAmount(),
                invoice.getIssuedAt(),
                invoice.getDueDate(),
                invoice.getAttachmentName());
    }

    public RefundResponse toResponse(Refund refund) {
        return new RefundResponse(
                refund.getId(),
                refund.getInvoice().getId(),
                refund.getInvoice().getInvoiceNumber(),
                refund.getAmount(),
                refund.getReason(),
                refund.getStatus(),
                refund.getCreatedAt());
    }
}
