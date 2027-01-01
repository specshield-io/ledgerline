package com.specshield.ledgerline.domain.recon;

/** One rule the matcher tried for a break, with its result code (e.g. FEE_DIFFERS) and a human-readable detail. */
public record RuleAttempt(MatchRule rule, String result, String detail) {}
