package com.specshield.ledgerline.config;

import com.specshield.ledgerline.application.LedgerProperties;
import com.specshield.ledgerline.domain.ledger.FeeSchedule;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Ledger and reconciliation wiring (ADR 0007). */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(LedgerProperties.class)
public class ReconConfig {

    /** The synthetic MockPay fee schedule that captures are booked with. */
    @Bean
    FeeSchedule feeSchedule(LedgerProperties properties) {
        return new FeeSchedule(properties.feeBps(), properties.feeFixedMinor());
    }
}
