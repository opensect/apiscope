package com.apiscope.sample.repository;

import com.apiscope.sample.entity.Payment;
import com.apiscope.sample.repository.dao.PaymentRecordDao;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

/**
 * AOP-visible REPOSITORY layer for payment operations.
 * {@link #createPaymentRecord} persists real {@link Payment} rows to the H2 database;
 * {@link #validatePaymentMethod} simulates the external payment-gateway call (no DB).
 *
 * <p>This class uses {@code @Repository} so that {@code FlowAspect} intercepts its
 * methods and shows a REPOSITORY step in the Flow Tracer execution diagram.
 */
@Repository
public class PaymentRepository {

    private final PaymentRecordDao paymentRecordDao;

    public PaymentRepository(PaymentRecordDao paymentRecordDao) {
        this.paymentRecordDao = paymentRecordDao;
    }

    /**
     * Validate a stored payment method via the (simulated) payment gateway.
     * No DB write — gateway calls are stateless.
     *
     * @param paymentMethodId identifier of the stored payment method
     * @return validation result with masked card details
     */
    public Map<String, Object> validatePaymentMethod(String paymentMethodId) {
        // The gateway is simulated, but not everything is valid: blank,
        // whitespace-bearing or absurdly long ids are rejected the way a
        // real gateway rejects a malformed stored-method reference.
        if (paymentMethodId == null || paymentMethodId.isBlank()
                || paymentMethodId.length() > 128
                || paymentMethodId.chars().anyMatch(Character::isWhitespace)) {
            return Map.of(
                    "paymentMethodId", paymentMethodId == null ? "" : paymentMethodId,
                    "valid",           false,
                    "type",            "UNKNOWN",
                    "maskedNumber",    "",
                    "expiryMonth",     0,
                    "expiryYear",      0
            );
        }
        simulateLatency(25);
        return Map.of(
                "paymentMethodId", paymentMethodId,
                "valid",           true,
                "type",            "CREDIT_CARD",
                "maskedNumber",    "**** **** **** 4242",
                "expiryMonth",     12,
                "expiryYear",      2028
        );
    }

    /**
     * Persist a new payment record in AUTHORISED state, with the actual
     * payment method and auth code, matching the checkout response.
     * Executes: {@code INSERT INTO payment (...) VALUES (...)}
     *
     * @param orderId         the order this payment belongs to
     * @param amount          the amount to charge in USD
     * @param paymentMethodId the payment method that was authorised
     * @param authCode        the authorisation code returned to the caller
     * @return created payment record
     */
    public Map<String, Object> createPaymentRecord(String orderId, double amount,
                                                   String paymentMethodId, String authCode) {
        String paymentRef = "PAY-" + UUID.randomUUID().toString()
                .replace("-", "").substring(0, 12).toUpperCase();

        Payment payment = new Payment();
        payment.setPaymentRef(paymentRef);
        payment.setOrderRef(orderId);
        payment.setAmount(amount);
        payment.setCurrency("USD");
        payment.setStatus("AUTHORISED");
        payment.setPaymentMethodId(paymentMethodId);
        payment.setAuthCode(authCode);
        payment.setCreatedAt(LocalDateTime.now());
        paymentRecordDao.save(payment);

        return Map.of(
                "paymentId",       paymentRef,
                "orderId",         orderId,
                "amount",          amount,
                "currency",        "USD",
                "status",          "AUTHORISED",
                "paymentMethodId", paymentMethodId,
                "authCode",        authCode,
                "createdAt",       payment.getCreatedAt().toString()
        );
    }

    private void simulateLatency(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
