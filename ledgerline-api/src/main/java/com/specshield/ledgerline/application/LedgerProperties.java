package com.specshield.ledgerline.application;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Ledger posting settings (ADR 0007, D3 and D5).
 *
 * @param processorAccountId the synthetic processor account that live webhook postings belong to
 * @param feeBps the MockPay fee rate in basis points
 * @param feeFixedMinor the MockPay fixed fee per capture, in cents
 */
@Validated
@ConfigurationProperties("ledgerline.ledger")
public record LedgerProperties(
        @DefaultValue("mp_acct_live") @NotBlank @Pattern(regexp = "mp_acct_[a-z0-9_]{1,24}")
        String processorAccountId,

        @DefaultValue("290") @PositiveOrZero @Max(10_000) int feeBps,
        @DefaultValue("30") @PositiveOrZero long feeFixedMinor) {}
