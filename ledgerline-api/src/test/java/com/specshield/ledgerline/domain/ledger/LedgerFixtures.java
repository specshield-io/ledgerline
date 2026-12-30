package com.specshield.ledgerline.domain.ledger;

import com.specshield.ledgerline.domain.Money;
import java.time.Instant;
import java.util.UUID;

/** Synthetic ids and times shared by the ledger unit tests. */
final class LedgerFixtures {

    static final Instant T0 = Instant.parse("2026-12-24T00:00:00Z");
    static final String ACCT = "mp_acct_0a1b2c3d";
    static final UUID ENTRY_ID = UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-000000000001");
    static final UUID ORDER_ID = UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-000000000002");
    static final String PAYMENT_ID = "mp_0000000000000001";
    static final String PAYOUT_ID = "po_3f9a1c2e00000001";

    private LedgerFixtures() {}

    static EntrySource source() {
        return new EntrySource(ENTRY_ID, "RECON_SEED", "seed-1", ACCT, T0);
    }

    static Money usd(long cents) {
        return Money.usd(cents);
    }

    static long debits(JournalEntry entry) {
        return sum(entry, Side.DEBIT);
    }

    static long credits(JournalEntry entry) {
        return sum(entry, Side.CREDIT);
    }

    private static long sum(JournalEntry entry, Side side) {
        return entry.lines().stream()
                .filter(l -> l.side() == side)
                .mapToLong(l -> l.amount().amountMinor())
                .sum();
    }
}
