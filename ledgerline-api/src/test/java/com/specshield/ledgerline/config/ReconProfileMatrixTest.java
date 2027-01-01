package com.specshield.ledgerline.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.bootstrap.DefaultBootstrapContext;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.DefaultResourceLoader;

/**
 * Which profile combinations turn the reconciliation generators on, read from the real application.yml. The hosted
 * demo runs prod,demo and must have them; prod alone must not. No profile means spring.profiles.default, which is local.
 */
class ReconProfileMatrixTest {

    @ParameterizedTest(name = "profiles [{0}] -> ledgerline.recon.enabled = {1}")
    @CsvSource({"'', true", "prod, false", "'prod,demo', true", "local, true", "test, false"})
    void reconEnabledPerProfile(String profiles, boolean expected) {
        StandardEnvironment environment = new StandardEnvironment();
        ConfigDataEnvironmentPostProcessor.applyTo(
                environment,
                new DefaultResourceLoader(),
                new DefaultBootstrapContext(),
                profiles.isBlank() ? new String[0] : profiles.split(","));

        assertThat(environment.getProperty("ledgerline.recon.enabled", Boolean.class, false))
                .isEqualTo(expected);
    }
}
