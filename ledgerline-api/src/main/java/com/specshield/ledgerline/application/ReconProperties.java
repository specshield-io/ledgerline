package com.specshield.ledgerline.application;

import com.specshield.ledgerline.domain.recon.BankFormat;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Three-way reconciliation settings (ADR 0007, D5, D9 and D10). Synthetic demo values, not any bank's or processor's.
 *
 * @param enabled whether the synthetic MockPay settlement-file and bank-statement generators exist
 * @param demoBusinessDate the fixed business date of scenario datasets
 * @param processorCutoffUtc MockPay's activity cutoff on the day before the business date: activity created at or
 *     after D-1 at this time stays unsettled
 * @param bankCutoffUtc a payout effective at or after this time is expected the next business day
 * @param arrivalWindowBusinessDays how many business days after its expected date a payout may still arrive
 * @param holidays non-business days besides Saturdays and Sundays
 * @param bankFormat the format the synthetic bank delivers statements in
 * @param approvalThresholdMinor a break effect at or above this needs a second person's approval
 * @param sev1ThresholdMinor a break of at least this amount is SEV1
 * @param suspenseMaxAgeBusinessDays how long an unidentified receipt may sit in suspense (1900)
 * @param disputeFeeMinor MockPay's synthetic dispute fee
 * @param openingBalanceMinor the synthetic bank account's opening balance in scenario datasets
 * @param bankAccountRef the synthetic bank account number
 */
@Validated
@ConfigurationProperties("ledgerline.recon")
public record ReconProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("2026-12-24") @NotNull LocalDate demoBusinessDate,
        @DefaultValue("22:00") @NotNull LocalTime processorCutoffUtc,
        @DefaultValue("21:00") @NotNull LocalTime bankCutoffUtc,
        @DefaultValue("2") @PositiveOrZero @Max(30) int arrivalWindowBusinessDays,
        @DefaultValue({"2026-12-25", "2027-01-01"}) @NotNull List<@NotNull LocalDate> holidays,
        @DefaultValue("BAI2") @NotNull BankFormat bankFormat,
        @DefaultValue("100000") @Positive long approvalThresholdMinor,
        @DefaultValue("1000000") @Positive long sev1ThresholdMinor,
        @DefaultValue("2") @PositiveOrZero @Max(30) int suspenseMaxAgeBusinessDays,
        @DefaultValue("1500") @PositiveOrZero long disputeFeeMinor,
        @DefaultValue("1500000") long openingBalanceMinor,

        @DefaultValue("000123456789") @NotBlank @Pattern(regexp = "[0-9]{6,17}")
        String bankAccountRef) {

    public ReconProperties {
        holidays = holidays == null ? List.of() : List.copyOf(holidays);
    }
}
