package com.apiscope.sample.billing;

/** Receipt for a multipart attachment upload against an invoice. */
public record AttachmentResponse(
        Long invoiceId,
        String invoiceNumber,
        String fileName,
        long sizeBytes,
        String contentType) {
}
