package com.specshield.ledgerline.domain.recon;

/** Where a break goes next, and whether it waits for a second person's approval first. */
public record LifecycleDecision(BreakStatus next, boolean requiresApproval) {}
