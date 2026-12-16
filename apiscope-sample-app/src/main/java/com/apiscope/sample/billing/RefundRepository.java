package com.apiscope.sample.billing;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/** Spring Data repository for refunds. */
public interface RefundRepository extends JpaRepository<Refund, Long> {

    List<Refund> findByInvoiceIdOrderByCreatedAtDesc(Long invoiceId);
}
