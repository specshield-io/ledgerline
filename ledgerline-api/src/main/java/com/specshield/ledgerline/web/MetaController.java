package com.specshield.ledgerline.web;

import com.specshield.ledgerline.config.BrowserMonitoringProperties;
import com.specshield.ledgerline.demo.DemoProperties;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.info.BuildProperties;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Meta", description = "About this deployment")
public class MetaController {

    @Schema(name = "Meta", description = "Banner data for UIs")
    public record MetaResponse(
            @Schema(description = "Always true: synthetic data only")
            boolean demo,

            @Schema(example = "03:00 UTC") String dataResetsAt,
            @Schema(example = "0.1.0-SNAPSHOT") String version,

            @Schema(description = "Commit of this build, or 'unknown'")
            String gitSha,

            @Schema(description = "Browser error reporting for the console; null when it is off", nullable = true)
            BrowserMonitoring sentry) {}

    @Schema(name = "BrowserMonitoring", description = "Sentry settings for the operations console")
    public record BrowserMonitoring(
            @Schema(description = "Sentry DSN of the console's project (public: it can only submit events)")
            String dsn,

            @Schema(example = "production") String environment,
            @Schema(description = "Git SHA of this build") String release) {}

    private final MetaResponse meta;

    public MetaController(
            DemoProperties demo, BrowserMonitoringProperties monitoring, ObjectProvider<BuildProperties> build) {
        BuildProperties info = build.getIfAvailable();
        BrowserMonitoring sentry = monitoring.enabled()
                ? new BrowserMonitoring(monitoring.sentryDsn(), monitoring.environment(), monitoring.release())
                : null;
        this.meta = new MetaResponse(
                true, demo.dataResetsAt(), info == null ? "unknown" : info.getVersion(), demo.gitSha(), sentry);
    }

    @GetMapping("/api/v1/meta")
    @Operation(summary = "Deployment banner: demo flag, data reset time, version, browser error reporting")
    MetaResponse meta() {
        return meta;
    }
}
