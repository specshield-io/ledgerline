/**
 * Pure reconciliation model (ADR 0007, D6 to D12): the synthetic MockPay settlement file, the synthetic bank statement
 * (BAI2 subset and CSV), their codecs, and the business-day calendar. Deterministic, with no Spring, JPA, Jakarta
 * Persistence or web imports (enforced by LL-A01). Amounts are signed {@code long} cents; decimals are parsed with
 * integer arithmetic, never floating point.
 */
package com.specshield.ledgerline.domain.recon;
