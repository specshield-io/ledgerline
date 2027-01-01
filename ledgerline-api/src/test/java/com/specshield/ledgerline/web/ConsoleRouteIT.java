package com.specshield.ledgerline.web;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;

import io.restassured.response.Response;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

/** The console's client-side routes survive a reload: the server forwards them to the console page. */
class ConsoleRouteIT extends ApiTestSupport {

    @Test
    @DisplayName("GET /recon serves the console page; a path below it is still denied")
    void reconRoute() {
        assumeThat(new ClassPathResource("static/index.html").exists())
                .as("built with the console (not -Dskip.frontend)")
                .isTrue();

        Response page = given().get("/recon?view=breaks&run=0194a1b2-c3d4-7e5f-8a6b-000000000001");
        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.contentType()).startsWith("text/html");
        assertThat(page.asString()).contains("<div id=\"root\"></div>");
        assertThat(page.header("Content-Security-Policy")).contains("frame-ancestors 'none'");

        Response unknown = given().get("/recon/unknown");
        assertThat(unknown.statusCode()).isEqualTo(403);
        assertThat(unknown.contentType()).startsWith("application/problem+json");
    }
}
