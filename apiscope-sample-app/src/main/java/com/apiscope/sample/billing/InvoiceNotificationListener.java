package com.apiscope.sample.billing;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * Async listener for {@link InvoiceCreatedEvent}: generates a receipt
 * reference and "notifies" the customer off the request thread. Recent
 * notifications are kept in a bounded in-memory log so the demo endpoint
 * can show the async work actually happened; a real service would send
 * email / publish to a broker here instead.
 */
@Component
public class InvoiceNotificationListener {

    private static final Logger log = LoggerFactory.getLogger(InvoiceNotificationListener.class);
    private static final int MAX_RECENT = 50;

    private final ConcurrentLinkedDeque<Notification> recent = new ConcurrentLinkedDeque<>();

    /** One processed notification, as shown by the recent-notifications endpoint. */
    public record Notification(String invoiceNumber, String customerEmail,
                               String receiptReference, Instant processedAt, String threadName) {
    }

    @Async
    @EventListener
    public void onInvoiceCreated(InvoiceCreatedEvent event) {
        String receiptReference = "RCPT-" + event.invoiceNumber();
        log.info("Receipt {} generated for {} ({} {}) — notification queued for {}",
                receiptReference, event.invoiceNumber(), event.amount(), event.currency(),
                event.customerEmail());
        recent.addFirst(new Notification(event.invoiceNumber(), event.customerEmail(),
                receiptReference, Instant.now(), Thread.currentThread().getName()));
        while (recent.size() > MAX_RECENT) {
            recent.pollLast();
        }
    }

    public List<Notification> recentNotifications() {
        return List.copyOf(recent);
    }
}
