/**
 * The synthetic bank (ADR 0007): it writes "SYNTHETIC BANK" statements for the demo account in BAI2 or CSV, and is off
 * unless {@code ledgerline.recon.enabled}. There is no real bank, account or network behind it.
 */
package com.specshield.ledgerline.bank;
