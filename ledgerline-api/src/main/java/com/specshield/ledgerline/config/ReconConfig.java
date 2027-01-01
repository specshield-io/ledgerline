package com.specshield.ledgerline.config;

import com.specshield.ledgerline.application.LedgerProperties;
import com.specshield.ledgerline.application.ReconAccountIds;
import com.specshield.ledgerline.application.ReconProperties;
import com.specshield.ledgerline.domain.ledger.FeeSchedule;
import com.specshield.ledgerline.domain.recon.BusinessCalendar;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Set;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Ledger and reconciliation wiring (ADR 0007). */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({LedgerProperties.class, ReconProperties.class})
public class ReconConfig {

    /** The synthetic MockPay fee schedule that captures are booked with. */
    @Bean
    FeeSchedule feeSchedule(LedgerProperties properties) {
        return new FeeSchedule(properties.feeBps(), properties.feeFixedMinor());
    }

    /** A fresh synthetic processor account per scenario run (ADR 0007, D5): {@code mp_acct_} and 8 random hex. */
    @Bean
    ReconAccountIds reconAccountIds() {
        SecureRandom random = new SecureRandom();
        return () -> "mp_acct_" + HexFormat.of().toHexDigits(random.nextInt());
    }

    /** Business days for payout arrival and suspense ageing: weekdays that are not configured holidays. */
    @Bean
    BusinessCalendar businessCalendar(ReconProperties properties) {
        return new BusinessCalendar(Set.copyOf(properties.holidays()));
    }
}
