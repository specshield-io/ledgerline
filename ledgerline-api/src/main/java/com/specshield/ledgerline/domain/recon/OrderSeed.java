package com.specshield.ledgerline.domain.recon;

import com.specshield.ledgerline.domain.OrderStatus;
import java.time.Instant;
import java.util.UUID;

/** A synthetic order of a scenario day, as MockPay captured it. */
public record OrderSeed(
        int n,
        UUID orderId,
        String merchantRef,
        long amountMinor,
        OrderStatus status,
        long refundedMinor,
        String paymentId,
        Instant capturedAt) {}
