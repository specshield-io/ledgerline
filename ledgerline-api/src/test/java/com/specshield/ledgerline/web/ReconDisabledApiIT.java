package com.specshield.ledgerline.web;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** The test profile leaves ledgerline.recon.enabled false, as prod does: reads work, scenarios do not start. */
class ReconDisabledApiIT extends ApiTestSupport {

    @Test
    @DisplayName("without the generators a scenario start is 503 recon-unavailable; the scenario list still works")
    void unavailable() {
        given().header(IdempotencyFilter.HEADER, "key-recon-disabled-1")
                .post("/api/v1/recon/scenarios/clean-day")
                .then()
                .statusCode(503)
                .contentType("application/problem+json")
                .body("type", org.hamcrest.Matchers.equalTo("urn:ledgerline:problem:recon-unavailable"))
                .body("status", org.hamcrest.Matchers.equalTo(503));

        assertThat(given().get("/api/v1/recon/scenarios")
                        .then()
                        .statusCode(200)
                        .extract()
                        .jsonPath()
                        .getList("slug"))
                .hasSize(13);
        assertThat(given().get("/api/v1/recon/runs")
                        .then()
                        .statusCode(200)
                        .extract()
                        .jsonPath()
                        .getList("$"))
                .isEmpty();
        assertThat(count("recon_runs")).isZero();
    }
}
