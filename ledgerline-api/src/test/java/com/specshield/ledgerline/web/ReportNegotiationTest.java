package com.specshield.ledgerline.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.web.HttpMediaTypeNotAcceptableException;

class ReportNegotiationTest {

    @Test
    @DisplayName("the report type follows Accept: JSON by default, the best quality wins, q=0 never")
    void choose() throws Exception {
        assertThat(ReconController.chooseReportType(null)).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(ReconController.chooseReportType(" ")).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(ReconController.chooseReportType("*/*")).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(ReconController.chooseReportType("text/markdown")).isEqualTo(ReconController.MARKDOWN);
        assertThat(ReconController.chooseReportType("text/csv")).isEqualTo(ReconController.CSV);
        assertThat(ReconController.chooseReportType("text/*")).isEqualTo(ReconController.MARKDOWN);
        assertThat(ReconController.chooseReportType("text/markdown;q=0.5, text/csv"))
                .isEqualTo(ReconController.CSV);
        assertThat(ReconController.chooseReportType("text/markdown;q=0, */*;q=0.1"))
                .isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(ReconController.chooseReportType("not a media type")).isEqualTo(MediaType.APPLICATION_JSON);
        assertThatThrownBy(() -> ReconController.chooseReportType("image/png"))
                .isInstanceOf(HttpMediaTypeNotAcceptableException.class);
        assertThatThrownBy(() -> ReconController.chooseReportType("text/markdown;q=0"))
                .isInstanceOf(HttpMediaTypeNotAcceptableException.class);
    }
}
