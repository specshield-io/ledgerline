package com.specshield.ledgerline.web;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import com.specshield.ledgerline.application.BankStatementIngestService;
import com.specshield.ledgerline.application.BankStatementSource;
import com.specshield.ledgerline.application.ProcessorSettlementSource;
import com.specshield.ledgerline.application.SettlementIngestService;
import com.specshield.ledgerline.bank.SyntheticBankStatementGenerator;
import com.specshield.ledgerline.mockpay.MockPaySettlementFileGenerator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

/** The test profile leaves ledgerline.recon.enabled false, as prod does. */
class ReconDisabledIT extends ApiTestSupport {

    @Autowired
    ApplicationContext context;

    @Test
    @DisplayName("with ledgerline.recon.enabled=false the synthetic file generators are absent and the app starts")
    void generatorsAbsent() {
        assertThat(context.getBeanProvider(ProcessorSettlementSource.class).getIfAvailable())
                .isNull();
        assertThat(context.getBeanProvider(BankStatementSource.class).getIfAvailable())
                .isNull();
        assertThat(context.getBeanNamesForType(MockPaySettlementFileGenerator.class))
                .isEmpty();
        assertThat(context.getBeanNamesForType(SyntheticBankStatementGenerator.class))
                .isEmpty();
        assertThat(context.getBean(SettlementIngestService.class)).isNotNull();
        assertThat(context.getBean(BankStatementIngestService.class)).isNotNull();
        given().get("/actuator/health").then().statusCode(200);
    }
}
