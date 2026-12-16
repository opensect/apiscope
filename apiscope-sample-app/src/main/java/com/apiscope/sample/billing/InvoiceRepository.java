package com.apiscope.sample.billing;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

/** Spring Data repository for invoices — pagination/sorting via {@link Pageable}. */
public interface InvoiceRepository extends JpaRepository<Invoice, Long> {

    Optional<Invoice> findByIdempotencyKey(String idempotencyKey);

    /**
     * Optional-filter search: null parameters mean "no filter", so one
     * query serves every combination instead of a finder per combination.
     */
    @Query("""
            select i from Invoice i
            where (:status is null or i.status = :status)
              and (:customerEmail is null
                   or lower(i.customerEmail) = lower(:customerEmail))
            """)
    Page<Invoice> search(@Param("status") InvoiceStatus status,
                         @Param("customerEmail") String customerEmail,
                         Pageable pageable);
}
