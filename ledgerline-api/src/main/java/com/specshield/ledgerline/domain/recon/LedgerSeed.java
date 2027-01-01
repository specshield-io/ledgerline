package com.specshield.ledgerline.domain.recon;

import com.specshield.ledgerline.domain.ledger.EntryType;
import java.time.Instant;

/**
 * A journal entry the scenario books before reconciliation: OPENING_BALANCE, a CAPTURE or REFUND of order {@code orderN},
 * or a PAYOUT already booked from its payout notification.
 *
 * @param orderN the order's number, 0 when the entry belongs to no order
 */
public record LedgerSeed(EntryType type, int orderN, String payoutId, long amountMinor, Instant effectiveAt) {}
